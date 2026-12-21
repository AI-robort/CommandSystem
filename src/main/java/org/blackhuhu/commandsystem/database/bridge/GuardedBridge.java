package org.blackhuhu.commandsystem.database.bridge;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.PermissionBridge;
import org.blackhuhu.commandsystem.database.account.Binding;
import org.blackhuhu.commandsystem.database.cache.BakeQueue;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;

import java.io.IOException;
import java.nio.file.Files;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** 签发时复制授权，不在表中存放当前调用者。每个等待者独立复核共享任务的结果。 */
public final class GuardedBridge implements PermissionBridge {
    enum Kind { READ, WATCH, WRITE }

    private final StorageBridges<?> target;
    private final BooleanSupplier allowed;
    private final Predicate<DataObject> accepts;
    private final Kind kind;
    private final StorageBridges.Operation operation;
    private final Binding binding;
    private final BakeQueue.Entry cache;
    private final boolean reuseArguments;
    private final ChangeSignal changes;
    private final DirtyMarkTransfer fileMark;
    private volatile ResolvedFile resolved;
    private final DirtyMarkTransfer mark = new DirtyMarkTransfer(this::notifyDirty);
    private volatile Runnable onDirty;

    GuardedBridge(StorageBridges<?> target, BooleanSupplier allowed, Predicate<DataObject> accepts,
                  Kind kind, StorageBridges.Operation operation) {
        this(target, allowed, accepts, kind, operation, new Binding(target.table(), target.table()), null, false);
    }

    private GuardedBridge(StorageBridges<?> target, BooleanSupplier allowed, Predicate<DataObject> accepts,
                          Kind kind, StorageBridges.Operation operation, Binding binding,
                          BakeQueue.Entry cache, boolean reuseArguments) {
        this.target = target;
        this.allowed = allowed;
        this.accepts = accepts;
        this.kind = kind;
        this.operation = operation;
        this.binding = binding;
        this.cache = cache;
        this.reuseArguments = reuseArguments;
        if (cache == null && (target.file() != null || kind == Kind.WATCH)) {
            changes = new ChangeSignal();
            fileMark = new DirtyMarkTransfer(this::sourceChanged);
            target.slot().changes().watch(fileMark);
        } else {
            changes = cache == null ? target.slot().changes() : cache.changes();
            fileMark = null;
        }
        changes.watch(mark);
        binding.watch(mark);
    }

    public GuardedBridge issue(Binding grant, BakeQueue queue, BakeQueue.Key key, boolean reuse) {
        if (target.table() != grant.table() || !grant.valid() || !allowed.getAsBoolean()) return null;
        var entry = kind != Kind.READ || key == null ? null : queue.entry(key, target.slot().changes(), target.file());
        return new GuardedBridge(target, allowed, accepts, kind, operation, grant, entry, reuse);
    }

    public boolean authorized() {
        return binding.valid() && allowed.getAsBoolean();
    }

    public boolean reading() {
        return kind != Kind.WRITE;
    }

    public boolean accepts(DataObject data) {
        return authorized() && accepts.test(data);
    }

    public boolean bakeable() {
        return cache != null;
    }

    public boolean usesCache(DataObject data) {
        return cache != null && (data == null || reuseArguments);
    }

    public BakeQueue.Product product(DataObject data) {
        if (!usesCache(data) || !accepts(data)) return null;
        return cache.product();
    }

    public CompletionStage<BakeQueue.Product> existingProduct() {
        if (cache == null || !accepts(null)) return CompletableFuture.completedFuture(null);
        if (target.file() != null) {
            try {
                watchFile();
            } catch (IOException failure) {
                return CompletableFuture.completedFuture(null);
            }
        }
        return cache.existing(() -> accepts(null));
    }

    /** 网络层只转发净转脏的通知，失效绑定不再发送。 */
    public void onDirty(Runnable callback) {
        onDirty = callback;
        if (mark.isDirty()) notifyDirty();
    }

    private void notifyDirty() {
        Runnable callback = onDirty;
        if (callback != null && binding.valid()) callback.run();
    }

    private void sourceChanged() {
        fileMark.markClean();
        changes.changed();
    }

    /** 每次定位只保留当前依赖。旧通知即使已排队，也不能污染新路径或取消别人的监听。 */
    private final class ResolvedFile {
        final DirtyMarkTransfer listener = new DirtyMarkTransfer(() -> {
            if (resolved == this && binding.valid()) changes.changed();
        });
    }

    /** 文件服务只弱引用标记，非缓存读取的标记随本桥一起释放。 */
    private void watchFile() throws IOException {
        if (target.watcher() == null) throw new IOException("本端文件服务未启动");
        try {
            if (cache != null) cache.watchFile(target.watcher());
            else target.watcher().watch(target.file(), fileMark);
        } catch (RuntimeException failure) {
            throw new IOException("文件监听失败", failure);
        }
    }

    @Override public BooleanSupplier getDirtyMark() {
        return mark::isDirty;
    }

    @Override public CompletionStage<Void> prepare() {
        try {
            requireValid();
            return target.prepare().thenRun(this::requireValid);
        } catch (RuntimeException failure) {
            return CompletableFuture.failedFuture(failure);
        }
    }

    private void requireValid() {
        if (!authorized()) throw new IllegalStateException("授权已失效，请重新申请句柄");
    }

    @Override public CompletionStage<DataObject> call(DataObject data) {
        try {
            if (!accepts(data)) return denied();
            if (kind == Kind.WRITE) return execute(data, data).thenCompose(value ->
                    accepts(data) ? CompletableFuture.completedFuture(value) : denied());
            mark.markClean();
            var version = changes.snapshot();
            if (target.file() != null) {
                watchFile();
                if (!Files.isRegularFile(target.file())) {
                    if (cache != null) cache.invalidate();
                    mark.markDirty();
                    return CompletableFuture.completedFuture(IssuedHandle.error("FILE_NOT_FOUND"));
                }
            }
            CompletionStage<DataObject> work;
            if (usesCache(data)) {
                work = cache.read(() -> accepts(data), () -> execute(null, data));
            } else {
                work = execute(data, data);
            }
            return work.thenCompose(value -> {
                if (!accepts(data)) return denied();
                if (!changes.current(version))
                    return CompletableFuture.completedFuture(data).thenComposeAsync(this::call);
                if (IssuedHandle.failed(value)) mark.markDirty();
                return CompletableFuture.completedFuture(value);
            }).whenComplete((value, failure) -> {
                if (failure != null) mark.markDirty();
            });
        } catch (IOException failure) {
            mark.markDirty();
            return CompletableFuture.completedFuture(IssuedHandle.error("WATCH_FAILED"));
        } catch (RuntimeException failure) {
            mark.markDirty();
            return CompletableFuture.failedFuture(failure);
        }
    }

    private CompletionStage<DataObject> execute(DataObject arguments, DataObject request) {
        if (!accepts(request)) return denied();
        if (kind == Kind.WATCH) {
            var file = new ResolvedFile();
            resolved = file;
            return operation.run(binding, arguments, () -> accepts(request), file.listener);
        }
        return operation.run(binding, arguments, () -> accepts(request), null);
    }

    private static CompletionStage<DataObject> denied() {
        return CompletableFuture.completedFuture(IssuedHandle.error("REAPPLY"));
    }
}

package org.blackhuhu.commandsystem.database.table;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.module.Module;
import org.blackhuhu.commandsystem.database.bridge.ChangeSignal;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;

/** 表中一个存储键的加载、占用和更新。读可并发，更新等已进入的操作完成，并拦住后来的操作。 */
public final class StorageSlot {
    private static final System.Logger LOG = System.getLogger(StorageSlot.class.getName());
    private static final class Tree {
        CompletableFuture<Void> releasing;
    }

    /** 同一轮更新后的调用可并发进入。异步任务交付后即可通知停止，任务结束后才能保存。 */
    private static final class Call {
        final CompletableFuture<Void> before;
        final CompletableFuture<Void> dispatched = new CompletableFuture<>();
        final CompletableFuture<Void> finished = new CompletableFuture<>();

        Call(CompletableFuture<Void> before) { this.before = before; }
    }

    private final Tree tree;
    private final AccountTable table;
    private final List<String> path;
    private final StorageIO io;
    private final Supplier<CompletionStage<DataStorage>> factory;
    private final Map<String, StorageSlot> children = new ConcurrentHashMap<>();
    private final LinkedHashSet<Call> calls = new LinkedHashSet<>();
    private final ChangeSignal changes = new ChangeSignal();
    private CompletableFuture<Void> updates = CompletableFuture.completedFuture(null);
    private CompletableFuture<Void> stopping;
    private CompletableFuture<Void> drained;
    private CompletableFuture<DataStorage> loading;
    private DataObject initial = new org.blackhuhu.commandsystem.util.data_object.DataObject();
    private volatile DataStorage ready;
    private volatile SnapshotTree.Access access;
    private volatile boolean closed;
    private volatile boolean timedOut;

    StorageSlot(AccountTable table, String key, StorageIO io, Supplier<CompletionStage<DataStorage>> factory) {
        this(table, new Tree(), List.of(key), io, factory);
    }

    private StorageSlot(AccountTable table, Tree tree, List<String> path, StorageIO io,
                        Supplier<CompletionStage<DataStorage>> factory) {
        this.table = table;
        this.tree = tree;
        this.path = path;
        this.io = io;
        this.factory = factory;
    }

    public ChangeSignal changes() {
        return changes;
    }

    /** 已受理的操作仍可完成提交，新调用和失效后的重试必须重新申请。 */
    public boolean closed() { return closed; }

    public StorageSlot child(String key) {
        synchronized (tree) {
            if (closed) throw new IllegalStateException("数据表已关闭");
            return children.computeIfAbsent(key, name -> {
                var keys = new ArrayList<>(path);
                keys.add(name);
                return new StorageSlot(table, tree, List.copyOf(keys), io, () -> invoke(parent -> {
                    var create = parent.childFactory(name);
                    if (create == null) return CompletableFuture.failedFuture(new NoSuchElementException(name));
                    return CompletableFuture.<DataStorage>supplyAsync(create::get);
                }));
            });
        }
    }

    DataStorage instance() {
        return ready;
    }

    private boolean releaseChild(DataStorage parent, String key) {
        var child = children.get(key);
        return child != null && child.release(() -> ready == parent);
    }

    Stream<DataStorage> instances() {
        return Stream.concat(Stream.ofNullable(ready), children.values().stream().flatMap(StorageSlot::instances));
    }

    /** 从通用 Module 入口分派，允许覆盖 init(Context) 或采用 DataStorage 的兼容重载。 */
    private void initialize(Module storage, SnapshotTree.Access binding, DataObject data, Runnable restore) {
        binding.beginInit();
        boolean success = false;
        try (var context = new StorageContextImpl(data, binding.node(), restore)) {
            storage.init(context);
            success = true;
        } finally {
            binding.endInit(success);
        }
    }

    private CompletionStage<DataStorage> load() {
        synchronized (tree) {
            if (ready != null) return CompletableFuture.completedFuture(ready);
            if (loading == null || loading.isCompletedExceptionally()) {
                DataObject data = initial;
                loading = factory.get().thenApplyAsync(storage -> {
                    var binding = io.tree().bind(path);
                    access = binding;
                    try {
                        if (storage instanceof DataStorage.Parent parent)
                            parent.attach(table, key -> releaseChild(parent, key));
                        initialize(storage, binding, data, () -> io.load(path, storage));
                        ready = storage;
                        return storage;
                    } catch (RuntimeException | Error failure) {
                        binding.revoke(true);
                        throw failure;
                    }
                }).toCompletableFuture();
            }
            return loading;
        }
    }

    public <R> CompletionStage<R> invoke(Function<DataStorage, CompletionStage<R>> operation) {
        Call call;
        synchronized (tree) {
            if (closed) return CompletableFuture.failedFuture(new IllegalStateException("数据表已关闭"));
            if (tree.releasing != null)
                return tree.releasing.thenCompose(unused -> invoke(operation)).minimalCompletionStage();
            call = new Call(updates);
            calls.add(call);
        }
        var result = call.before.thenCompose(ignored -> load()).thenCompose(storage -> {
            try {
                return operation.apply(storage);
            } finally {
                call.dispatched.complete(null);
            }
        });
        return result.whenComplete((value, failure) -> {
            synchronized (tree) {
                calls.remove(call);
            }
            if (failure != null) call.dispatched.complete(null);
            call.finished.complete(null);
        }).minimalCompletionStage();
    }

    private CompletableFuture<Void> idle() {
        return CompletableFuture.allOf(calls.stream().map(call -> call.finished).toArray(CompletableFuture[]::new));
    }

    /** 复用正常加载流程，直到整批 start 结束才解除占用，避免等待同伴时被释放或更新。 */
    CompletableFuture<DataStorage> prepareStart(CompletableFuture<Void> finished) {
        var initialized = new CompletableFuture<DataStorage>();
        invoke(storage -> {
            initialized.complete(storage);
            return finished;
        }).whenComplete((unused, failure) -> {
            if (failure != null) initialized.completeExceptionally(failure);
        });
        return initialized;
    }

    CompletionStage<Void> update(DataObject data) {
        var value = org.blackhuhu.commandsystem.util.data_object.DataObject.copyOf(Objects.requireNonNull(data));
        synchronized (tree) {
            if (closed) return CompletableFuture.failedFuture(new IllegalStateException("数据表已关闭"));
            if (tree.releasing != null)
                return tree.releasing.thenCompose(unused -> update(value)).minimalCompletionStage();
            var previous = idle();
            var changed = CompletableFuture.allOf(previous, updates).thenRunAsync(() -> {
                if (ready != null) initialize(ready, access, value, null);
                initial = value;
                markDirty();
            });
            updates = changed.handle((unused, failure) -> null);
            return changed.minimalCompletionStage();
        }
    }

    public void markDirty() {
        changes.changed();
        children.values().forEach(StorageSlot::markDirty);
    }

    /** 普通世界保存只采集空闲树，不与正在执行的异步操作争用同一实例。 */
    void checkpoint() {
        synchronized (tree) {
            if (!closed && !busy()) saveTree(false);
        }
    }

    private void collect(StorageIO.Batch next, boolean releasing) {
        for (var child : children.values()) child.collect(next, releasing);
        // 只跳过未停稳的节点。未写入的路径自然保留上次快照及已有配置文件。
        if (ready == null || timedOut) return;
        try {
            next.save(path, ready);
            if (releasing) ready.saveOnRelease();
        } catch (RuntimeException failure) {
            throw new IllegalStateException("保存数据失败 " + path, failure);
        }
    }

    private void saveTree(boolean releasing) {
        var next = io.beginSave();
        collect(next, releasing);
        next.commit();
    }

    void save() {
        synchronized (tree) {
            if (closed || busy()) throw new IllegalStateException("存储仍在使用或已关闭 " + path);
            saveTree(true);
        }
    }

    private boolean busy() {
        return tree.releasing != null || !calls.isEmpty() || !updates.isDone()
                || children.values().stream().anyMatch(StorageSlot::busy);
    }

    private void reset() {
        children.values().forEach(StorageSlot::reset);
        if (access != null) access.revoke(false);
        access = null;
        ready = null;
        loading = null;
        stopping = null;
    }

    boolean release() {
        return release(() -> true);
    }

    private boolean release(BooleanSupplier ownerValid) {
        var shutdown = new StorageShutdown();
        var released = new CompletableFuture<Void>();
        var pending = new ArrayList<CompletableFuture<Void>>();
        synchronized (tree) {
            if (!ownerValid.getAsBoolean() || closed || ready == null || busy()) return false;
            tree.releasing = released;
            prepareRelease(shutdown, pending);
        }
        try {
            table.awaitRelease(shutdown.begin(pending));
            synchronized (tree) {
                if (hasTimeout()) {
                    // 同一子树还有任务未停稳，不能丢弃实例。正常节点照常提交快照。
                    saveTree(false);
                    return false;
                }
                saveTree(true);
                reset();
            }
            markDirty();
            return true;
        } finally {
            synchronized (tree) {
                tree.releasing = null;
                if (!closed && ready != null) clearStops();
            }
            released.complete(null);
        }
    }

    private boolean hasTimeout() {
        return timedOut || children.values().stream().anyMatch(StorageSlot::hasTimeout);
    }

    private void prepareRelease(StorageShutdown shutdown, List<CompletableFuture<Void>> pending) {
        for (var child : children.values()) child.prepareRelease(shutdown, pending);
        if (ready != null) pending.add(stopAfter(shutdown));
    }

    private void clearStops() {
        stopping = null;
        children.values().forEach(StorageSlot::clearStops);
    }

    /** 封闭本棵树。等同一端各表都封闭后再发送停止通知，在树锁外运行模块代码。 */
    CompletableFuture<Void> drain(StorageShutdown shutdown) {
        synchronized (tree) {
            closed = true;
            var pending = new ArrayList<CompletableFuture<?>>();
            if (tree.releasing != null) pending.add(tree.releasing);
            for (var child : children.values()) pending.add(child.drain(shutdown));
            if (ready != null || !calls.isEmpty() || !updates.isDone()) pending.add(stopAfter(shutdown));
            drained = CompletableFuture.allOf(pending.toArray(CompletableFuture[]::new));
            return drained;
        }
    }

    private CompletableFuture<Void> dispatched() {
        if (calls.isEmpty()) return updates;
        // 后一批调用可能被 update 挡住，update 又在等当前任务结束。必须先给当前批发 stop。
        var first = calls.getFirst().before;
        return CompletableFuture.allOf(calls.stream().takeWhile(call -> call.before == first)
                .map(call -> call.dispatched).toArray(CompletableFuture[]::new));
    }

    private CompletableFuture<Void> stopAfter(StorageShutdown shutdown) {
        if (stopping == null) {
            if (timedOut && access != null) access.pauseWrites(false);
            var settled = shutdown.stop(() -> ready, dispatched(), CompletableFuture.allOf(idle(), updates));
            stopping = settled.handle((result, failure) -> {
                if (failure != null) throw new IllegalStateException("停止存储失败 " + path, failure);
                timedOut = result == StorageShutdown.Result.TIMED_OUT;
                if (timedOut && access != null) access.pauseWrites(true);
                if (timedOut) LOG.log(System.Logger.Level.WARNING, "存储停止超时，本轮上限 "
                        + StorageShutdown.TIMEOUT_SECONDS + " 秒，跳过本次保存，保留已有快照 " + table.scope() + " / " + path);
                return null;
            });
        }
        return stopping;
    }

    void finishClose() {
        synchronized (tree) {
            // 数据表已等完所有树。失败树不能用尚不稳定的数据覆盖最后一次成功快照。
            try {
                drained.join();
                saveTree(true);
            } catch (RuntimeException failure) {
                io.tree().discard(path);
                throw failure;
            } finally {
                reset();
            }
        }
    }
}

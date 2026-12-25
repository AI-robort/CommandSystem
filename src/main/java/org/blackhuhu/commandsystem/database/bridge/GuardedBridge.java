package org.blackhuhu.commandsystem.database.bridge;

import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.PermissionBridge;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.database.handle.BusinessData;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.jetbrains.annotations.ApiStatus;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** 当前桥独享授权和标记。异步阶段不占用表锁，提交前在表内验证仍持有原绑定。 */
@ApiStatus.Internal
public final class GuardedBridge<T extends DataStorage> implements PermissionBridge {
    @FunctionalInterface
    interface Action<T> {
        CompletionStage<DataObject> apply(T storage, AccountTable.Operation operation, DataObject input,
                                          DirtyMarkTransfer dirty);
    }

    private final AccountTable table;
    private final List<String> path;
    private final Class<T> type;
    private final List<Path> sources;
    private final BooleanSupplier allowed;
    private final Predicate<DataObject> accepts;
    private final Action<T> action;
    private final boolean prepareWrite;
    private volatile Runnable notification;
    private final DirtyMarkTransfer mark = new DirtyMarkTransfer(this::notifyDirty);
    private final BooleanSupplier view = mark::isDirty;
    private final ChangeSignal changes;
    private final ChangeSignal shared;

    GuardedBridge(AccountTable table, List<String> path, Class<T> type, List<Path> sources, BooleanSupplier allowed,
                  Predicate<DataObject> accepts, boolean prepareWrite, Action<T> action) {
        this.table = table;
        this.path = path;
        this.type = type;
        this.sources = sources;
        this.allowed = Objects.requireNonNull(allowed);
        this.accepts = Objects.requireNonNull(accepts);
        this.action = action;
        this.prepareWrite = prepareWrite;
        this.changes = table.watch(path, mark);
        this.shared = table.sharedSignal(path);
    }

    public boolean authorized() {
        try { return table.valid() && !(prepareWrite && table.publicOnly()) && allowed.getAsBoolean(); }
        catch (RuntimeException invalid) { return false; }
    }

    /** 空读取只受本次玩家绑定约束，建号、换号或断线都会使原句柄失效。 */
    public static GuardedBridge<DataStorage> empty(AccountTable table) {
        return new GuardedBridge<>(table, List.of(), DataStorage.class, List.of(),
                table::publicOnly, input -> input == null, false, null);
    }

    public boolean grantedBy(AccountTable issuer) { return table == issuer && authorized(); }
    @Override public BooleanSupplier getDirtyMark() { return view; }

    /** 跨端会话只订阅通知，不能取得可写标记。 */
    public void onDirty(Runnable notify) {
        notification = notify;
        if (notify != null && mark.isDirty()) notifyDirty();
    }

    private void notifyDirty() {
        var callback = notification;
        if (callback != null) callback.run();
    }

    @Override public CompletionStage<Void> prepare() {
        if (!authorized()) return CompletableFuture.failedStage(new IllegalStateException("REAPPLY"));
        if (action == null) return CompletableFuture.completedStage(null);
        try {
            return table.prepare(path).thenAccept(storage -> {
                if (!authorized()) throw new IllegalStateException("REAPPLY");
                type.cast(storage);
            });
        } catch (RuntimeException failure) {
            return CompletableFuture.failedStage(failure);
        }
    }

    private boolean accepts(DataObject data) {
        try { return accepts.test(data); }
        catch (RuntimeException invalid) { return false; }
    }

    @Override public CompletionStage<DataObject> call(DataObject data) {
        return call(data, null);
    }

    /** 网络端仅为发起换绑的这一次调用提供回执，普通桥仍走原来的交付路径。 */
    public CompletionStage<DataObject> call(DataObject data, AccountTable.ConnectionChange connection) {
        if (!authorized()) return IssuedHandle.failure("REAPPLY");
        final DataObject input;
        try { input = data == null ? null : data.copy(); }
        catch (IllegalArgumentException invalid) { return IssuedHandle.failure("INVALID_INPUT"); }
        if (!accepts(input)) return IssuedHandle.failure("INVALID_INPUT");
        if (action == null) return CompletableFuture.completedStage(new org.blackhuhu.commandsystem.util.data_object.DataObject());
        var result = new CompletableFuture<DataObject>();
        try {
            table.acquire(path, allowed, !prepareWrite).whenComplete((op, error) -> {
                if (error != null) {
                    result.complete(IssuedHandle.error(authorized() ? "LOAD_FAILED" : "REAPPLY"));
                    return;
                }
                execute(op, input, result, connection);
            });
        } catch (RuntimeException invalid) {
            result.complete(IssuedHandle.error("REAPPLY"));
        }
        return result.minimalCompletionStage();
    }

    private void execute(AccountTable.Operation op, DataObject input, CompletableFuture<DataObject> result,
                         AccountTable.ConnectionChange connection) {
        try {
            if (!authorized() || !accepts(input)) {
                op.close();
                result.complete(IssuedHandle.error("REAPPLY"));
                return;
            }
            if (!type.isInstance(op.storage())) {
                op.close();
                result.complete(IssuedHandle.error("TYPE_MISMATCH"));
                return;
            }
            mark.markClean();
            // 签发只关联绑定失效。首次读取后才应收到源数据变更，预加载不能污染其他新桥。
            long version = changes.watch(mark);
            long sharedVersion = shared.watch(mark);
            for (var file : sources) table.watcher().watch(file, mark);
            var stage = Objects.requireNonNull(action.apply(type.cast(op.storage()), op, input, mark));
            stage.whenComplete((answer, error) -> deliver(op, input, version, sharedVersion, answer, error, result, connection));
        } catch (IOException error) {
            op.close();
            mark.markDirty();
            result.complete(IssuedHandle.error("WATCH_FAILED"));
        } catch (Throwable failure) {
            deliver(op, input, changes.version(), shared.version(), null, failure, result, connection);
        }
    }

    private void deliver(AccountTable.Operation op, DataObject input, long version, long sharedVersion,
                         DataObject answer, Throwable error,
                         CompletableFuture<DataObject> result, AccountTable.ConnectionChange connection) {
        DataObject output = null;
        Throwable failure = null;
        try (op) {
            if (!authorized() || !accepts(input)) output = IssuedHandle.error("REAPPLY");
            else if (table.publicOnly() && missingAccount(error))
                output = new org.blackhuhu.commandsystem.util.data_object.DataObject();
            else if (error != null) failure = error;
            else if (answer == null || !BusinessData.valid(answer, false)) output = IssuedHandle.error("INVALID_RESULT");
            else if (IssuedHandle.failed(answer)) output = answer.copy();
            else if (!op.modified() && (version != changes.version() || sharedVersion != shared.version()))
                output = IssuedHandle.error("REAPPLY");
            else {
                output = answer.copy();
                op.commit();
                if (!authorized()) output = IssuedHandle.error("REAPPLY");
            }
        } catch (IllegalStateException stale) {
            output = IssuedHandle.error("REAPPLY");
        } catch (Throwable invalid) {
            failure = invalid;
        }
        if (failure != null || IssuedHandle.failed(output)) mark.markDirty();
        if (failure != null) result.completeExceptionally(failure);
        else if (!IssuedHandle.failed(output) && op.selection() != null) {
            // 原表已释放调用许可。换绑会撤销原桥，不能让旧授权接触新账号的数据。
            try {
                ServerAccountManager.Lifecycle.select(table, op.selection(), connection).whenComplete((reply, problem) -> {
                    if (problem != null || IssuedHandle.failed(reply)) mark.markDirty();
                    if (problem != null) result.completeExceptionally(problem);
                    else result.complete(reply);
                });
            } catch (RuntimeException expired) {
                mark.markDirty();
                result.complete(IssuedHandle.error("REAPPLY"));
            }
        } else result.complete(output);
    }

    private static boolean missingAccount(Throwable failure) {
        while (failure instanceof CompletionException && failure.getCause() != null) failure = failure.getCause();
        return failure instanceof AccountTable.AccountRequired;
    }
}

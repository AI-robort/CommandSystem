package org.blackhuhu.commandsystem.database.bridge;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.database.bridge.BridgeFactory;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.PermissionBridge;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.file_watch.FileWatchService;
import org.blackhuhu.commandsystem.database.account.Binding;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.blackhuhu.commandsystem.database.table.StorageSlot;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** 只绑定目标描述。执行和预加载均从表中取得本次有效的实例。 */
public record StorageBridges<T extends DataStorage>(AccountTable table, StorageSlot slot, Class<T> type,
                                                     FileWatchService watcher, Path file)
        implements BridgeFactory<T> {
    @FunctionalInterface
    interface Operation {
        CompletionStage<DataObject> run(Binding grant, DataObject data, BooleanSupplier allowed, DirtyMarkTransfer dirty);
    }

    @Override public PermissionBridge wrap(BiFunction<T, DataObject, CompletionStage<DataObject>> read,
                                           BooleanSupplier allowed) {
        return wrap(read, allowed, data -> true);
    }

    @Override public PermissionBridge wrap(BiFunction<T, DataObject, CompletionStage<DataObject>> read,
                                           BooleanSupplier allowed, Predicate<DataObject> accepts) {
        return new GuardedBridge(this, allowed, accepts, GuardedBridge.Kind.READ, (grant, data, valid, dirty) ->
                slot.invoke(storage -> valid.getAsBoolean() ? read.apply(type.cast(storage), data)
                        : CompletableFuture.completedFuture(IssuedHandle.error("REAPPLY"))));
    }

    @Override public PermissionBridge watch(BiFunction<T, DirtyMarkTransfer, CompletionStage<DataObject>> read,
                                            BooleanSupplier allowed) {
        return observe(null, read, allowed);
    }

    @Override public PermissionBridge snapshot(String variant, BiFunction<T, DirtyMarkTransfer, CompletionStage<DataObject>> read,
                                               BooleanSupplier allowed) {
        if (variant.isBlank()) throw new IllegalArgumentException("快照键为空");
        return observe(variant, read, allowed);
    }

    private PermissionBridge observe(String variant, BiFunction<T, DirtyMarkTransfer, CompletionStage<DataObject>> read,
                                     BooleanSupplier allowed) {
        return new GuardedBridge(this, allowed, args -> variant == null || args == null, GuardedBridge.Kind.WATCH, (grant, data, valid, dirty) ->
                slot.invoke(storage -> valid.getAsBoolean() ? read.apply(type.cast(storage), dirty)
                        : CompletableFuture.completedFuture(IssuedHandle.error("REAPPLY"))), variant);
    }

    @Override public PermissionBridge write(BiFunction<T, DataObject, CompletionStage<Supplier<DataObject>>> prepare,
                                            BooleanSupplier allowed, Predicate<DataObject> accepts) {
        return new GuardedBridge(this, allowed, accepts, GuardedBridge.Kind.WRITE, (grant, data, valid, dirty) ->
                slot.invoke(storage -> {
                    if (!valid.getAsBoolean()) return CompletableFuture.completedFuture(IssuedHandle.error("REAPPLY"));
                    return prepare.apply(type.cast(storage), data).thenApply(commit -> {
                        var result = grant.commit(valid, commit);
                        if (!IssuedHandle.failed(result)) slot.markDirty();
                        return result;
                    });
                }));
    }

    @Override public <C extends DataStorage> BridgeFactory<C> child(String key, Class<C> child) {
        if (key.isBlank()) throw new IllegalArgumentException("下属键为空");
        return new StorageBridges<>(table, slot.child(key), child, watcher, file);
    }

    @Override public BridgeFactory<T> source(Path path) {
        return new StorageBridges<>(table, slot, type, watcher, path.toAbsolutePath().normalize());
    }

    CompletionStage<Void> prepare() {
        return slot.invoke(storage -> {
            type.cast(storage);
            return CompletableFuture.completedFuture(null);
        });
    }
}

package org.blackhuhu.commandsystem.database.bridge;

import org.blackhuhu.commandsystem.api.database.bridge.BridgeFactory;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.PermissionBridge;
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.jetbrains.annotations.ApiStatus;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** 签发只选择路径、存储类型和操作。不在包装中保留业务实例或加载任务。 */
@ApiStatus.Internal
public final class BridgeBuilder<T extends DataStorage> implements BridgeFactory<T> {
    private final AccountTable table;
    private final List<String> path;
    private final Class<T> type;
    private final List<Path> sources;

    public BridgeBuilder(AccountTable table, List<String> path, Class<T> type) {
        this(table, path, type, List.of());
    }

    private BridgeBuilder(AccountTable table, List<String> path, Class<T> type, List<Path> sources) {
        this.table = table;
        this.path = List.copyOf(path);
        this.type = Objects.requireNonNull(type);
        this.sources = List.copyOf(sources);
    }

    private PermissionBridge bind(BooleanSupplier allowed, Predicate<DataObject> accepts, boolean prepareWrite,
                                  GuardedBridge.Action<T> action) {
        return new GuardedBridge<>(table, path, type, sources, allowed, accepts, prepareWrite, action);
    }

    @Override public PermissionBridge wrap(Read<T, DataObject> read, BooleanSupplier allowed) {
        return wrap(read, allowed, data -> true);
    }

    @Override public PermissionBridge wrap(Read<T, DataObject> read, BooleanSupplier allowed, Predicate<DataObject> accepts) {
        Objects.requireNonNull(read);
        return bind(allowed, accepts, false, (storage, op, input, dirty) -> read.apply(storage, op.table(), input));
    }

    @Override public PermissionBridge wrap(MarkedRead<T> read, BooleanSupplier allowed) {
        return wrap(read, allowed, data -> true);
    }

    @Override public PermissionBridge wrap(MarkedRead<T> read, BooleanSupplier allowed, Predicate<DataObject> accepts) {
        Objects.requireNonNull(read);
        return bind(allowed, accepts, false, (storage, op, input, dirty) -> read.apply(storage, op.table(), input, dirty));
    }

    @Override public PermissionBridge wrap(String key, BooleanSupplier allowed) {
        return wrap(key, allowed, input -> true);
    }

    @Override public PermissionBridge wrap(String key, BooleanSupplier allowed, Predicate<DataObject> accepts) {
        var declaration = table.declaration(path);
        var entry = declaration == null ? null : declaration.bridges().get(key);
        return bind(() -> entry != null && allowed.getAsBoolean(), accepts, false,
                (storage, op, input, dirty) -> entry.call(op.table(), input, dirty));
    }

    @Override public PermissionBridge watch(Read<T, DirtyMarkTransfer> read, BooleanSupplier allowed) {
        Objects.requireNonNull(read);
        return bind(allowed, input -> input == null, false, (storage, op, input, dirty) ->
                read.apply(storage, op.table(), dirty));
    }

    @Override public PermissionBridge snapshot(String variant, Read<T, DirtyMarkTransfer> read, BooleanSupplier allowed) {
        Objects.requireNonNull(variant);
        return watch(read, allowed);
    }

    @Override public PermissionBridge write(Write<T> prepare, BooleanSupplier allowed, Predicate<DataObject> accepts) {
        Objects.requireNonNull(prepare);
        return bind(allowed, accepts, true, (storage, op, input, dirty) ->
                prepare.prepare(storage, op.node(), input).thenApply(commit -> {
                    if (!allowed.getAsBoolean() || !accepts.test(input)) throw new IllegalStateException("写入授权已失效");
                    op.enableWrites();
                    var answer = commit.apply(op.node());
                    op.table().markDirty(path.getFirst());
                    return answer;
                }));
    }

    @Override public <C extends DataStorage> BridgeFactory<C> child(String key, Class<C> childType) {
        if (key.isBlank() || key.equals("..") || key.equals(".") || key.indexOf('\0') >= 0)
            throw new IllegalArgumentException("无效的子模块键");
        var next = new ArrayList<>(path);
        next.add(key);
        return new BridgeBuilder<>(table, next, childType, sources);
    }

    @Override public BridgeFactory<T> source(Path file) {
        var next = new ArrayList<>(sources);
        next.add(file.toAbsolutePath().normalize());
        return new BridgeBuilder<>(table, path, type, next);
    }
}

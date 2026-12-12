package org.blackhuhu.commandsystem.subsystem.database.control_pack;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackData;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.PackSelection;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/** 账号句柄可以跨切号保留，返回给调用方的入口只持有本次授权，不能重绑到另一个玩家。 */
@Version("1.0.0")
@RegisterDatabase(key = ControlPackData.KEY, side = Side.COMMON)
public final class ControlPackDataImpl implements ControlPackData {
    private final ControlPackDataImpl owner;
    private final ControlPackRuntime runtime;
    private final Supplier<PackSelection> selection;

    public ControlPackDataImpl() {
        this(null, null, null);
    }

    private ControlPackDataImpl(ControlPackDataImpl owner, ControlPackRuntime runtime, Supplier<PackSelection> selection) {
        this.owner = owner;
        this.runtime = runtime;
        this.selection = selection;
    }

    public ControlPackDataImpl scoped(ControlPackDataImpl previous, ControlPackRuntime runtime,
                                      Supplier<PackSelection> selection) {
        if (runtime == null) throw new IllegalStateException("数据库尚未装配控制包");
        if (previous != null && previous.owner == this) return previous;
        return new ControlPackDataImpl(this, runtime, selection);
    }

    @Override
    @DataGetter(key = READ, side = Side.SERVER)
    public CompletionStage<DataObject> read(DataObject args, DirtyMarkTransfer dirty) {
        try {
            if (args.values().size() != 1 || !args.values().containsKey("key")) {
                throw new IllegalArgumentException("控制包读取只接受内容键 key");
            }
            return runtime.read(selection.get(), args.getString("key"), dirty);
        } catch (RuntimeException failure) {
            return CompletableFuture.failedFuture(failure);
        }
    }

    // 两端分别调用本地烘焙器。COMMON 读取入口会创建跨端请求桩。
    @DataGetter(key = READ, side = Side.CLIENT)
    public CompletionStage<DataObject> readLocal(DataObject args, DirtyMarkTransfer dirty) {
        return read(args, dirty);
    }

    @Override public void init(DataObject data) {}
    @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) { return Optional.empty(); }
    @Override public boolean release(String key) { return false; }
    @Override public void saveOnRelease() {}
}

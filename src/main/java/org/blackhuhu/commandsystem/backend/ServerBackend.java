package org.blackhuhu.commandsystem.backend;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry;
import org.blackhuhu.commandsystem.api.backend.command.CommandDispatcher;
import org.blackhuhu.commandsystem.api.backend.command.CommandSource;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandMessage;
import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.backend.command.CommandRuntime;
import org.blackhuhu.commandsystem.backend.command.ServerCommandDispatcher;
import org.blackhuhu.commandsystem.database.server.ServerDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** 绑定本服和账号主表，按真实连接或宿主身份签发来源。所有来源共用本服的分发器。 */
public final class ServerBackend extends BackendRegistryImpl implements BackendRegistry.Server, CommandDispatcher.Remote {
    private final ServerCommandDispatcher dispatcher;
    private MinecraftServer server;
    private ServerDatabaseRegistryImpl master;

    public ServerBackend(DataCodecRegistry objects, Supplier<Side> caller, Supplier<ServerDatabaseRegistry> database) {
        super(Side.SERVER, objects, caller, database);
        dispatcher = commands.createServerDispatcher(() -> server, player -> player(player, Side.CLIENT));
    }

    public void attach(MinecraftServer server, ServerDatabaseRegistryImpl database) {
        if (this.server != null) throw new IllegalStateException("已绑定服务器");
        this.server = Objects.requireNonNull(server);
        master = Objects.requireNonNull(database);
    }

    /** 服务端入口从真实连接签发，只在该连接和该次账号绑定内可用。 */
    public CommandSource player(ServerPlayer player, Side caller) {
        if (server == null || !server.isSameThread() || player.server != server || caller == Side.COMMON)
            throw new SecurityException("无效的调用来源");
        var connection = Objects.requireNonNull(player.connection);
        var id = player.getUUID();
        var view = master.forConnection(id, connection::isAcceptingMessages, connection);
        return commands.player(caller, id, view, () -> view.bindingLive() && connection.isAcceptingMessages());
    }

    /** 独立主体不借用玩家账号。 */
    public CommandSource virtualPlayer(UUID id, BooleanSupplier alive) {
        return commands.virtualPlayer(id, alive);
    }

    public CommandSource system() {
        return commands.system();
    }

    @Override public CompletionStage<DataObject> execute(String input, DirtyMarkTransfer dirty) {
        // 独立宿主可通过构造器绑定来源。游戏中的服务端没有隐式系统身份。
        return server == null ? super.execute(input, dirty) : commands.forbidden();
    }

    @Override public CompletionStage<DataObject> executeForAccount(ServerDatabaseRegistry database, String input,
                                                                  DirtyMarkTransfer dirty) {
        if (server == null) return super.executeForAccount(database, input, dirty);
        if (!(database instanceof ServerDatabaseRegistryImpl view) || !view.boundTo(master) || !CommandRuntime.valid(view))
            return commands.forbidden();
        var source = commands.player(Side.SERVER, view.boundPlayerId(), view, () -> CommandRuntime.valid(view));
        return dispatcher.execute(source, input, dirty);
    }

    @Override public CommandDispatcher dispatcher() { return dispatcher; }
    public void tick() { dispatcher.tick(); }

    @Override public CompletionStage<DataObject> execute(CommandSource source, String input, DirtyMarkTransfer dirty) {
        return dispatcher.execute(source, input, dirty);
    }

    @Override public CompletionStage<DataObject> executeRemote(CommandSource source, CommandMessage.Request request,
                                                               DirtyMarkTransfer dirty) {
        return dispatcher.executeRemote(source, request, dirty);
    }

    @Override public State state() { return dispatcher.state(); }
    @Override public CompletionStage<Void> termination() { return dispatcher.termination(); }
    @Override public void close() { dispatcher.close(); }

    @Override public void saveOnRelease() {
        close();
        super.saveOnRelease();
    }
}

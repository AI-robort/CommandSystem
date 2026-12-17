package org.blackhuhu.commandsystem.network.database;

import com.google.common.hash.Hashing;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.extensions.ICommonPacketListener;
import net.neoforged.neoforge.event.GameShuttingDownEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.network.command.CommandConnection;
import org.blackhuhu.commandsystem.network.command.CommandPayload;
import net.minecraft.network.protocol.PacketFlow;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.gui_vm.GuiRegistry;
import org.blackhuhu.commandsystem.register_list.AutoRegistryHandler;
import org.blackhuhu.commandsystem.subsystem.backend.command.BackendRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.backend.command.ServerBackend;
import org.blackhuhu.commandsystem.subsystem.database.DatabasePaths;
import org.blackhuhu.commandsystem.subsystem.database.client.ClientDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.server.AccountSavedData;
import org.blackhuhu.commandsystem.subsystem.database.server.DatabaseSession;
import org.blackhuhu.commandsystem.subsystem.database.server.ServerDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.gui_vm.GuiRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** 客户端和服务端各自装配注册表。网络通道按连接创建，单人游戏也通过载荷传输快照。 */
@EventBusSubscriber(modid = Commandsystem.MODID)
public final class DatabaseNetwork {
    private static final Logger LOGGER = LoggerFactory.getLogger(DatabaseNetwork.class);
    private static final Map<MinecraftServer, ServerRuntime> SERVERS = new ConcurrentHashMap<>();
    private static volatile ClientRuntime client;

    private DatabaseNetwork() {}

    /** 宿主按当前服务器取得主表。玩家身份必须由本次调用的真实来源确定。 */
    public static ServerDatabaseRegistryImpl server(MinecraftServer server) {
        ServerRuntime runtime = SERVERS.get(server);
        if (runtime == null) throw new IllegalStateException("服务端数据库尚未启动或已关闭");
        return runtime.database;
    }

    /** 客户端启动后即可使用本地存储，远程读取还需要已连接的服务器。 */
    public static ClientDatabaseRegistryImpl client() {
        ClientRuntime runtime = client;
        if (runtime == null) throw new IllegalStateException("客户端数据库尚未启动或已关闭");
        return runtime.database;
    }

    /** 与当前客户端界面共用的后端，监听绑定到该运行时。 */
    public static BackendRegistry clientBackend() {
        ClientRuntime runtime = client;
        if (runtime == null) throw new IllegalStateException("客户端后端尚未启动或已关闭");
        return runtime.backend;
    }

    @SubscribeEvent
    public static void register(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar("2").optional();
        registrar.playBidirectional(CommandPayload.TYPE, CommandPayload.CODEC, DatabaseNetwork::receiveCommand);
        registrar.playToServer(DatabasePayload.TO_SERVER, DatabasePayload.codec(DatabasePayload.TO_SERVER),
                DatabaseNetwork::receiveServer);
        registrar.playToClient(DatabasePayload.TO_CLIENT, DatabasePayload.codec(DatabasePayload.TO_CLIENT),
                DatabaseNetwork::receiveClient);
    }

    @SubscribeEvent
    public static void start(ServerStartingEvent event) {
        SERVERS.computeIfAbsent(event.getServer(), ServerRuntime::new);
    }

    @SubscribeEvent
    public static void stop(ServerStoppedEvent event) {
        ServerRuntime runtime = SERVERS.remove(event.getServer());
        if (runtime != null) runtime.close();
    }

    @SubscribeEvent
    public static void login(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            ServerRuntime runtime = SERVERS.get(player.server);
            if (runtime != null) runtime.connect(player);
        }
    }

    @SubscribeEvent
    public static void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            ServerRuntime runtime = SERVERS.get(player.server);
            if (runtime != null) {
                ServerPeer peer = runtime.peers.remove(player.connection);
                if (peer != null) peer.close();
            }
        }
    }

    @SubscribeEvent
    public static void tick(ServerTickEvent.Post event) {
        ServerRuntime runtime = SERVERS.get(event.getServer());
        if (runtime != null) runtime.tick();
    }

    private static void receiveCommand(CommandPayload payload, IPayloadContext context) {
        if (context.connection().getPacketListener() != context.listener()) return;
        if (context.flow() == PacketFlow.SERVERBOUND) {
            if (!(context.player() instanceof ServerPlayer player) || player.connection != context.listener()) return;
            var runtime = SERVERS.get(player.server);
            var peer = runtime == null ? null : runtime.peers.get(context.listener());
            if (peer != null && peer.player.equals(player.getUUID())) peer.commands.receive(payload);
        } else {
            var runtime = client;
            if (runtime == null || !context.listener().isAcceptingMessages()) return;
            if (runtime.channel == null) runtime.connect(context.listener());
            if (runtime.channel.listener == context.listener()) runtime.commands.receive(payload);
        }
    }

    private static void receiveServer(DatabasePayload payload, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player) || player.connection != context.listener()) return;
        ServerRuntime runtime = SERVERS.get(player.server);
        if (runtime == null) return;
        ServerPeer peer = runtime.peers.get(context.listener());
        if (peer != null) peer.channel.receive(payload, peer.session::receive);
    }

    private static void receiveClient(DatabasePayload payload, IPayloadContext context) {
        ICommonPacketListener listener = context.listener();
        if (!listener.isAcceptingMessages() || context.connection().getPacketListener() != listener) return;
        // 首次绑定可能在登录事件之前送达，旧连接的迟到包不能替换已发布的新连接。
        ClientRuntime runtime = client;
        if (runtime == null) return;
        if (runtime.channel == null) runtime.connect(listener);
        if (runtime.channel.listener == listener) runtime.channel.receive(payload, runtime.database::receive);
    }

    private static final class ServerRuntime {
        final DataObjectCodec objects = AutoRegistryHandler.createDataObjects();
        final ServerDatabaseRegistryImpl database;
        final BackendRegistry backend;
        final MinecraftServer server;
        final Map<ICommonPacketListener, ServerPeer> peers = new IdentityHashMap<>();

        ServerRuntime(MinecraftServer server) {
            this.server = server;
            database = AccountSavedData.open(server.overworld(), objects);
            AutoRegistryHandler.installDatabase(Side.SERVER, database);
            try {
                DataObject initial = objects.builder().build();
                database.init(initial);
                backend = AutoRegistryHandler.createBackend(Side.SERVER, objects, () -> Side.SERVER,
                        () -> { throw new SecurityException("服务端指令需要原调用账号"); });
                ((ServerBackend) backend).attach(server, database);
                backend.init(initial);
            } catch (RuntimeException failure) {
                database.close();
                throw failure;
            }
        }

        void connect(ServerPlayer player) {
            if (player.connection == null || !player.connection.hasChannel(DatabasePayload.TO_CLIENT)) return;
            peers.computeIfAbsent(player.connection, listener -> {
                var channel = new DatabaseChannel(listener, DatabasePayload.TO_CLIENT, objects);
                var session = new DatabaseSession(database, player.getUUID(), objects, channel::send);
                UUID id = player.getUUID();
                var commands = new CommandConnection(listener, backend, objects, session::commandBinding,
                        () -> server.getPlayerList().getPlayer(id));
                return new ServerPeer(id, channel, session, commands);
            });
        }

        void tick() {
            ((ServerBackend) backend).tick();
            database.pollFileChanges();
            var iterator = peers.values().iterator();
            while (iterator.hasNext()) {
                ServerPeer peer = iterator.next();
                if (!peer.channel.active()) {
                    iterator.remove();
                    peer.close();
                    continue;
                }
                try {
                    peer.channel.expire();
                    peer.session.tick();
                    peer.commands.tick();
                } catch (RuntimeException failure) {
                    // 仅中止失败的连接，其他玩家的绑定、回包和订阅仍在本轮处理。
                    iterator.remove();
                    peer.close();
                    LOGGER.warn("数据库会话同步失败，关闭该连接", failure);
                    peer.channel.listener.disconnect(Component.translatable("disconnect.genericReason", "数据库同步失败"));
                }
            }
        }

        void close() {
            peers.values().forEach(ServerPeer::close);
            peers.clear();
            backend.saveOnRelease();
            database.close();
        }
    }

    private record ServerPeer(UUID player, DatabaseChannel channel, DatabaseSession session,
                              CommandConnection commands) {
        void close() {
            commands.close();
            channel.close();
            session.close();
        }
    }

    private static final class ClientRuntime {
        final DataObjectCodec objects = AutoRegistryHandler.createDataObjects();
        final ClientDatabaseRegistryImpl database;
        final BackendRegistry backend;
        final GuiRegistryImpl gui;
        volatile DatabaseChannel channel;
        CommandConnection commands;

        ClientRuntime() {
            database = new ClientDatabaseRegistryImpl(objects, this::send);
            AutoRegistryHandler.installDatabase(Side.CLIENT, database);
            try {
                database.init(objects.builder().build());
                backend = AutoRegistryHandler.createBackend(Side.CLIENT, objects, () -> Side.CLIENT,
                        () -> { throw new SecurityException("客户端不能注入服务端数据库"); });
                try {
                    ((BackendRegistryImpl) backend).attachLocal(database, net.minecraft.client.Minecraft.getInstance());
                    backend.init(objects.builder().build());
                    gui = AutoRegistryHandler.createGui(backend);
                    gui.init(objects.builder().build());
                } catch (RuntimeException | Error failure) {
                    backend.saveOnRelease();
                    throw failure;
                }
            } catch (RuntimeException | Error failure) {
                database.close();
                throw failure;
            }
        }

        void send(DataObject message) {
            DatabaseChannel current = channel;
            if (current == null) throw new IllegalStateException("客户端数据库尚未连接");
            current.send(message);
        }

        void connect(ICommonPacketListener listener) {
            if (channel != null && channel.listener == listener) return;
            disconnect(null);
            database.connect(cacheDirectory(listener));
            commands = new CommandConnection(listener, backend, objects, database::commandBinding, null);
            channel = new DatabaseChannel(listener, DatabasePayload.TO_SERVER, objects);
        }

        /** 本地连接按实际存档隔离。跨端连接只把服务器地址摘要用作目录名。 */
        private static Path cacheDirectory(ICommonPacketListener listener) {
            Connection connection = listener.getConnection();
            Path client = DatabasePaths.clientCache();
            if (connection.isMemoryConnection()) {
                var server = net.minecraft.client.Minecraft.getInstance().getSingleplayerServer();
                if (server != null) {
                    return client.resolve(DatabasePaths.worldId(server.getWorldPath(LevelResource.ROOT)));
                }
            }
            var info = listener instanceof net.minecraft.client.multiplayer.ClientPacketListener packets
                    ? packets.getServerData() : null;
            String address = info == null ? null : info.ip;
            if (address == null || address.isBlank()) {
                var remote = connection.getRemoteAddress();
                address = remote == null ? UUID.randomUUID().toString() : remote.toString();
            }
            String id = Hashing.sha256().hashUnencodedChars(address.strip().toLowerCase(Locale.ROOT)).toString();
            return client.resolve(id);
        }

        void disconnect(Connection connection) {
            DatabaseChannel old = channel;
            if (old == null || connection != null && old.listener.getConnection() != connection) return;
            channel = null;
            commands.close();
            commands = null;
            old.close();
            database.disconnect();
        }

        void close() {
            try {
                try {
                    gui.close();
                } finally {
                    backend.saveOnRelease();
                }
            } finally {
                disconnect(null);
                database.close();
            }
        }
    }

    /** 隔离物理客户端事件类型，独立服务端只加载外层的通用处理器。 */
    @EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
    public static final class ClientEvents {
        private ClientEvents() {}

        /** 客户端后端就绪后发布。创建出的界面由调用方绘制、分发输入并关闭。 */
        public static GuiRegistry gui() {
            ClientRuntime runtime = client;
            if (runtime == null) throw new IllegalStateException("客户端界面尚未启动或已关闭");
            return runtime.gui;
        }

        @SubscribeEvent
        public static void setup(FMLClientSetupEvent event) {
            event.enqueueWork(() -> { client = new ClientRuntime(); });
        }

        @SubscribeEvent
        public static void login(ClientPlayerNetworkEvent.LoggingIn event) {
            if (!(event.getConnection().getPacketListener() instanceof ICommonPacketListener listener)) return;
            client.connect(listener);
        }

        @SubscribeEvent
        public static void logout(ClientPlayerNetworkEvent.LoggingOut event) {
            if (client != null) client.disconnect(event.getConnection());
        }

        @SubscribeEvent
        public static void tick(ClientTickEvent.Post event) {
            ClientRuntime runtime = client;
            if (runtime == null) return;
            DatabaseChannel channel = runtime.channel;
            if (channel != null) {
                if (!channel.active()) runtime.disconnect(channel.listener.getConnection());
                else {
                    channel.expire();
                    runtime.commands.tick();
                }
            }
            runtime.database.tick();
        }

        @SubscribeEvent
        public static void stop(GameShuttingDownEvent event) {
            ClientRuntime runtime = client;
            try {
                if (runtime != null) runtime.close();
            } finally {
                client = null;
            }
        }
    }
}

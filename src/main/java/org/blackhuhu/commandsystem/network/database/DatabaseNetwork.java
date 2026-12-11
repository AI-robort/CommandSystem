package org.blackhuhu.commandsystem.network.database;

import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.common.extensions.ICommonPacketListener;
import net.neoforged.neoforge.event.GameShuttingDownEvent;
import net.neoforged.neoforge.event.OnDatapackSyncEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.register_list.AutoRegistryHandler;
import org.blackhuhu.commandsystem.subsystem.database.client.ClientDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.file_web.FileWebRuntime;
import org.blackhuhu.commandsystem.subsystem.database.server.AccountSavedData;
import org.blackhuhu.commandsystem.subsystem.database.server.DatabaseSession;
import org.blackhuhu.commandsystem.subsystem.database.server.ServerDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.IdentityHashMap;
import java.util.Map;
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

    @SubscribeEvent
    public static void register(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar("1").optional();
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

    @SubscribeEvent
    public static void reload(OnDatapackSyncEvent event) {
        // 仅在服务端替换资源管理器后刷新，玩家登录时不重复解析。
        if (event.getPlayer() != null) return;
        ServerRuntime runtime = SERVERS.get(event.getPlayerList().getServer());
        if (runtime != null) runtime.files.reloadResources();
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
        final FileWebRuntime files;
        final Map<ICommonPacketListener, ServerPeer> peers = new IdentityHashMap<>();

        ServerRuntime(MinecraftServer server) {
            database = AccountSavedData.open(server.overworld(), objects);
            AutoRegistryHandler.installDatabase(Side.SERVER, database);
            files = new FileWebRuntime(FMLPaths.CONFIGDIR.get().resolve("command_system"),
                    server::getResourceManager, AutoRegistryHandler.createWebNodeFactories(Side.SERVER));
            database.attachFileWeb(files);
            database.init(objects.builder().build());
        }

        void connect(ServerPlayer player) {
            if (player.connection == null || !player.connection.hasChannel(DatabasePayload.TO_CLIENT)) return;
            peers.computeIfAbsent(player.connection, listener -> {
                var channel = new DatabaseChannel(listener, DatabasePayload.TO_CLIENT, objects);
                var session = new DatabaseSession(database, player.getUUID(), objects, channel::send);
                return new ServerPeer(channel, session);
            });
        }

        void tick() {
            files.tick();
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
            database.close();
        }
    }

    private record ServerPeer(DatabaseChannel channel, DatabaseSession session) {
        void close() {
            channel.close();
            session.close();
        }
    }

    private static final class ClientRuntime {
        final DataObjectCodec objects = AutoRegistryHandler.createDataObjects();
        final ClientDatabaseRegistryImpl database;
        final FileWebRuntime files;
        volatile DatabaseChannel channel;

        ClientRuntime() {
            database = new ClientDatabaseRegistryImpl(objects, message -> {
                DatabaseChannel current = channel;
                if (current == null) throw new IllegalStateException("客户端数据库尚未连接");
                current.send(message);
            });
            AutoRegistryHandler.installDatabase(Side.CLIENT, database);
            files = new FileWebRuntime(FMLPaths.CONFIGDIR.get().resolve("command_system"),
                    () -> net.minecraft.client.Minecraft.getInstance().getResourceManager(),
                    AutoRegistryHandler.createWebNodeFactories(Side.CLIENT));
            database.attachFileWeb(files);
            database.init(objects.builder().build());
        }

        void connect(ICommonPacketListener listener) {
            if (channel != null && channel.listener == listener) return;
            disconnect(null);
            channel = new DatabaseChannel(listener, DatabasePayload.TO_SERVER, objects);
        }

        void disconnect(Connection connection) {
            DatabaseChannel old = channel;
            if (old == null || connection != null && old.listener.getConnection() != connection) return;
            channel = null;
            old.close();
            database.disconnect();
        }
    }

    /** 隔离物理客户端事件类型，独立服务端只加载外层的通用处理器。 */
    @EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
    public static final class ClientEvents {
        private ClientEvents() {}

        @SubscribeEvent
        public static void setup(FMLClientSetupEvent event) {
            event.enqueueWork(() -> { client = new ClientRuntime(); });
        }

        @SubscribeEvent
        public static void reload(RegisterClientReloadListenersEvent event) {
            event.registerReloadListener((ResourceManagerReloadListener) manager -> {
                ClientRuntime runtime = client;
                if (runtime != null) runtime.files.reloadResources();
            });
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
                else channel.expire();
            }
            runtime.database.tick();
            runtime.files.tick();
        }

        @SubscribeEvent
        public static void stop(GameShuttingDownEvent event) {
            ClientRuntime runtime = client;
            client = null;
            if (runtime != null) {
                runtime.disconnect(null);
                runtime.database.close();
            }
        }
    }
}

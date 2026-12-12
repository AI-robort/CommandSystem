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
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry;
import org.blackhuhu.commandsystem.api.backend.lua.LuaKernel;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.gui_vm.GuiRegistry;
import org.blackhuhu.commandsystem.register_list.AutoRegistryHandler;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.cache.CachePeer;
import org.blackhuhu.commandsystem.subsystem.database.cache.ResourceCacheRuntime;
import org.blackhuhu.commandsystem.subsystem.database.client.ClientDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.command_system.CommandSystemRuntime;
import org.blackhuhu.commandsystem.subsystem.database.construction.ConstructionClient;
import org.blackhuhu.commandsystem.subsystem.database.construction.ConstructionServer;
import org.blackhuhu.commandsystem.subsystem.database.control_pack.ControlPackRuntime;
import org.blackhuhu.commandsystem.subsystem.database.file_web.FileWebRuntime;
import org.blackhuhu.commandsystem.subsystem.database.lua_code_library.ClientLuaSave;
import org.blackhuhu.commandsystem.subsystem.database.server.AccountSavedData;
import org.blackhuhu.commandsystem.subsystem.database.server.DatabaseSession;
import org.blackhuhu.commandsystem.subsystem.database.server.ServerDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.gui_vm.GuiRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.IdentityHashMap;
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

    /** 已确认施工订单的服务端存储。由服务端业务在主线程写入。 */
    public static ConstructionServer construction(MinecraftServer server) {
        ServerRuntime runtime = SERVERS.get(server);
        if (runtime == null) throw new IllegalStateException("服务端数据库尚未启动或已关闭");
        return runtime.construction;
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
        var runtime = SERVERS.computeIfAbsent(event.getServer(), ServerRuntime::new);
        // 先发布本次运行时，读档重跑的业务方法才能查到同一张服务端表。
        runtime.database.replayLua();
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
        if (runtime != null) {
            runtime.files.reloadResources();
            runtime.cache.refresh();
            runtime.packs.refresh();
        }
    }

    private static void receiveServer(DatabasePayload payload, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player) || player.connection != context.listener()) return;
        ServerRuntime runtime = SERVERS.get(player.server);
        if (runtime == null) return;
        ServerPeer peer = runtime.peers.get(context.listener());
        if (peer != null) peer.channel.receive(payload, message -> {
            if (belongsTo(message, "cache.")) peer.cache.receive(message);
            else if (belongsTo(message, "construction.")) peer.construction.receive(message);
            else peer.session.receive(message);
        });
    }

    private static boolean belongsTo(DataObject message, String prefix) {
        try {
            return message.getString("op").startsWith(prefix);
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    private static void receiveClient(DatabasePayload payload, IPayloadContext context) {
        ICommonPacketListener listener = context.listener();
        if (!listener.isAcceptingMessages() || context.connection().getPacketListener() != listener) return;
        // 首次绑定可能在登录事件之前送达，旧连接的迟到包不能替换已发布的新连接。
        ClientRuntime runtime = client;
        if (runtime == null) return;
        if (runtime.channel == null) runtime.connect(listener);
        if (runtime.channel.listener == listener) runtime.channel.receive(payload, message -> {
            if (belongsTo(message, "cache.")) runtime.peer.receive(message);
            else if (belongsTo(message, "construction.")) runtime.construction.receive(message);
            else runtime.database.receive(message);
        });
    }

    /** 本端只装配一份核心。Lua 指令按帧注入账号，不能把主表作为缺省玩家绑定。 */
    private record LuaRuntime(BackendRegistry backend, LuaKernel kernel) implements AutoCloseable {
        static LuaRuntime start(Side side, DataObjectCodec objects, DatabaseRegistryImpl database) {
            var backend = AutoRegistryHandler.createBackend(side, objects, () -> side,
                    () -> { throw new SecurityException("当前调用没有绑定服务端账号"); });
            backend.init(objects.builder().build());
            var kernel = backend.get(LuaKernel.KEY, LuaKernel.class)
                    .orElseThrow(() -> new IllegalStateException("未登记 Lua 核心 " + side));
            try {
                database.attachLua(kernel, objects);
                return new LuaRuntime(backend, kernel);
            } catch (RuntimeException failure) {
                kernel.close();
                throw failure;
            }
        }

        void tick() {
            kernel.executor().tick();
        }

        @Override public void close() {
            try {
                kernel.close();
            } finally {
                backend.saveOnRelease();
            }
        }
    }

    /** 两端共用配置目录。空配置第一次启动也创建目录，文件网初始化时即有确定的实际根。 */
    private static Path configurationRoot() {
        return FMLPaths.getOrCreateGameRelativePath(FMLPaths.CONFIGDIR.get().resolve("command_system"));
    }

    private static final class ServerRuntime {
        final DataObjectCodec objects = AutoRegistryHandler.createDataObjects();
        final ServerDatabaseRegistryImpl database;
        final ResourceCacheRuntime cache;
        final CommandSystemRuntime data;
        final ControlPackRuntime packs;
        final ConstructionServer construction;
        final MinecraftServer server;
        final FileWebRuntime files;
        final LuaRuntime lua;
        final Map<ICommonPacketListener, ServerPeer> peers = new IdentityHashMap<>();

        ServerRuntime(MinecraftServer server) {
            this.server = server;
            database = AccountSavedData.open(server.overworld(), objects);
            AutoRegistryHandler.installDatabase(Side.SERVER, database);
            var root = configurationRoot();
            var factories = AutoRegistryHandler.createWebNodeFactories(Side.SERVER);
            files = new FileWebRuntime(root, server::getResourceManager, factories);
            database.attachFileWeb(files);
            try {
                var registry = AutoRegistryHandler.createResourceCache(Side.SERVER, root, objects);
                cache = new ResourceCacheRuntime(root, registry, objects);
                database.attachResourceCache(cache);
                packs = new ControlPackRuntime(root, server::getResourceManager,
                        AutoRegistryHandler.createControlPacks(Side.SERVER), objects, registry);
                database.attachControlPacks(packs);
                cache.start();
                data = new CommandSystemRuntime(AutoRegistryHandler.createCommandSystemData(
                        Side.SERVER, packs.registry(), registry, factories), packs, files, objects);
                database.attachCommandSystem(data);
                packs.refresh();
                construction = new ConstructionServer(database, packs, objects);
                database.init(objects.builder().build());
                lua = LuaRuntime.start(Side.SERVER, objects, database);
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
                return new ServerPeer(player.getUUID(), channel, session, construction.connect(player.getUUID(), channel::send),
                        cache.connect(player.getUUID(), channel::send));
            });
        }

        void tick() {
            files.tick();
            cache.tick();
            data.tick();
            packs.tick();
            lua.tick();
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
                    peer.cache.tick();
                    var player = server.getPlayerList().getPlayer(peer.player);
                    if (player != null && player.connection == peer.channel.listener) {
                        peer.construction.tick(peer.session.announcedTag(), player.level().dimension(), player.position());
                    }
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
            // ServerStoppedEvent 位于世界最后一次保存之后，不要再用取消后的空帧清单覆盖存档。
            try {
                lua.close();
            } finally {
                peers.values().forEach(ServerPeer::close);
                peers.clear();
                database.close();
            }
        }
    }

    private record ServerPeer(UUID player, DatabaseChannel channel, DatabaseSession session,
                              ConstructionServer.Peer construction, CachePeer cache) {
        void close() {
            cache.close();
            channel.close();
            session.close();
        }
    }

    private static final class ClientRuntime {
        final DataObjectCodec objects = AutoRegistryHandler.createDataObjects();
        final ClientDatabaseRegistryImpl database;
        final ResourceCacheRuntime cache;
        final CommandSystemRuntime data;
        CachePeer peer;
        final ControlPackRuntime packs;
        final ConstructionClient construction;
        final FileWebRuntime files;
        final LuaRuntime lua;
        final GuiRegistryImpl gui;
        final ClientLuaSave save = new ClientLuaSave(FMLPaths.GAMEDIR.get().resolve("commandsystem/client-lua.dat"), objects);
        volatile DatabaseChannel channel;

        ClientRuntime() {
            database = new ClientDatabaseRegistryImpl(objects, this::send);
            AutoRegistryHandler.installDatabase(Side.CLIENT, database);
            var root = configurationRoot();
            var factories = AutoRegistryHandler.createWebNodeFactories(Side.CLIENT);
            files = new FileWebRuntime(root,
                    () -> net.minecraft.client.Minecraft.getInstance().getResourceManager(), factories);
            database.attachFileWeb(files);
            try {
                var registry = AutoRegistryHandler.createResourceCache(Side.CLIENT, root, objects);
                cache = new ResourceCacheRuntime(root, registry, objects);
                database.attachResourceCache(cache);
                packs = new ControlPackRuntime(root,
                        () -> net.minecraft.client.Minecraft.getInstance().getResourceManager(),
                        AutoRegistryHandler.createControlPacks(Side.CLIENT), objects, registry);
                database.attachControlPacks(packs);
                construction = new ConstructionClient(objects, packs, registry, database::accountTag, this::send);
                database.attachConstruction(construction);
                cache.start();
                data = new CommandSystemRuntime(AutoRegistryHandler.createCommandSystemData(
                        Side.CLIENT, packs.registry(), registry, factories), packs, files, objects);
                database.attachCommandSystem(data);
                packs.refresh();
                database.init(objects.builder().build());
                lua = LuaRuntime.start(Side.CLIENT, objects, database);
                try {
                    gui = AutoRegistryHandler.createGui(lua.backend());
                    gui.init(objects.builder().build());
                } catch (RuntimeException | Error failure) {
                    lua.close();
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
            peer = cache.connect(null, this::send);
            channel = new DatabaseChannel(listener, DatabasePayload.TO_SERVER, objects);
        }

        void disconnect(Connection connection) {
            DatabaseChannel old = channel;
            if (old == null || connection != null && old.listener.getConnection() != connection) return;
            channel = null;
            peer.close();
            peer = null;
            old.close();
            database.disconnect();
            construction.reset();
        }

        void close() {
            // 层清理时仍可访问本地存储。界面清理失败也要保存脚本并停止后端。
            try (lua) {
                try {
                    gui.close();
                } finally {
                    save.save(database);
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
            event.enqueueWork(() -> {
                var runtime = new ClientRuntime();
                client = runtime;
                runtime.save.load(runtime.database);
            });
        }

        @SubscribeEvent
        public static void reload(RegisterClientReloadListenersEvent event) {
            event.registerReloadListener((ResourceManagerReloadListener) manager -> {
                ClientRuntime runtime = client;
                if (runtime != null) {
                    runtime.files.reloadResources();
                    runtime.cache.refresh();
                    runtime.packs.refresh();
                }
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
                else {
                    channel.expire();
                    if (channel.listener.hasChannel(DatabasePayload.TO_SERVER)) runtime.peer.tick();
                }
            }
            runtime.database.tick();
            runtime.files.tick();
            runtime.cache.tick();
            runtime.data.tick();
            runtime.packs.tick();
            var level = net.minecraft.client.Minecraft.getInstance().level;
            runtime.construction.tick(level == null ? null : level.dimension());
            runtime.lua.tick();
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

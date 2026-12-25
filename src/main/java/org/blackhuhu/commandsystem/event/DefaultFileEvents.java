package org.blackhuhu.commandsystem.event;

import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.event.GameShuttingDownEvent;
import net.neoforged.neoforge.event.OnDatapackSyncEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.database.cache.BakeBackend;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.backend.ClientBackend;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.database.registry.DefaultFiles;
import org.blackhuhu.commandsystem.util.Side;

/** 配置通知可能早于本端注册表，也可能来自文件线程。只在资源就绪的本端主线程分派。 */
@EventBusSubscriber(modid = Commandsystem.MODID)
public final class DefaultFileEvents {
    private static volatile boolean clientPending;
    private static volatile boolean serverPending;

    private DefaultFileEvents() {}

    @SubscribeEvent
    public static void onConfig(ModConfigEvent event) {
        if (!(event instanceof ModConfigEvent.Loading || event instanceof ModConfigEvent.Reloading)) return;
        ModConfig config = event.getConfig();
        if (!Commandsystem.MODID.equals(config.getModId()) || config.getLoadedConfig() == null) return;
        // 连接远端时收到的 SERVER 配置是内存副本，不能触发本地写盘。
        try {
            config.getFullPath();
        } catch (IllegalStateException inMemory) {
            return;
        }
        if (config.getType() != ModConfig.Type.SERVER) clientPending = true;
        if (config.getType() != ModConfig.Type.CLIENT) serverPending = true;
    }

    // 数据库和公共文件服务都在 NORMAL 阶段启动。首次构建也覆盖未登记 TOML 的模组。
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void start(ServerStartingEvent event) {
        prepareServer(event.getServer());
    }

    @SubscribeEvent
    public static void reload(OnDatapackSyncEvent event) {
        if (event.getPlayer() != null) return;
        prepareServer(event.getPlayerList().getServer());
        ServerAccountManager.Lifecycle.resourcesChanged();
    }

    @SubscribeEvent
    public static void tick(ServerTickEvent.Post event) {
        if (serverPending) prepareServer(event.getServer());
    }

    private static void prepareServer(MinecraftServer server) {
        serverPending = false;
        DefaultFiles.prepare(ServerAccountManager.getInstance().getRegistry(), Side.SERVER,
                FMLPaths.CONFIGDIR.get(), FileWatchEvents.files(), server.getResourceManager());
    }

    @EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
    public static final class Client {
        private static boolean ready;

        private Client() {}

        @SubscribeEvent
        public static void register(RegisterClientReloadListenersEvent event) {
            event.registerReloadListener((ResourceManagerReloadListener) resources -> {
                boolean reload = ready;
                prepare(resources);
                if (reload) ClientManager.Lifecycle.resourcesChanged();
            });
        }

        @SubscribeEvent
        public static void tick(ClientTickEvent.Post event) {
            if (ready && clientPending) prepare(Minecraft.getInstance().getResourceManager());
        }

        private static void prepare(ResourceManager resources) {
            clientPending = false;
            var manager = ClientManager.getInstance();
            DefaultFiles.prepare(manager.getRegistry(), Side.CLIENT,
                    FMLPaths.CONFIGDIR.get(), FileWatchEvents.files(), resources);
            // 首次加载资源标志着客户端静态数据就绪。重载和进出世界都不重复启动烘焙。
            if (!ready) {
                ready = true;
                ClientBackend.getInstance().function(new CallIdentity.SystemIdentity() {}, BakeBackend.KEY);
            }
        }

        @SubscribeEvent
        public static void shutdown(GameShuttingDownEvent event) {
            ready = false;
            clientPending = false;
        }
    }
}

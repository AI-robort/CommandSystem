package org.blackhuhu.commandsystem.event.data_base;

import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.event.GameShuttingDownEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.database.cache.BakeBackend;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.backend.ServerBackend;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.database.ServerAccountManager;

/** 按端启停管理器。服务端启动完成时，默认文件已在 ServerStartingEvent 阶段准备好。 */
@EventBusSubscriber(modid = Commandsystem.MODID)
public final class DatabaseRegistryEvents {
    private DatabaseRegistryEvents() {}

    @SubscribeEvent
    public static void start(ServerStartingEvent event) {
        var server = event.getServer();
        ServerAccountManager.Lifecycle.start(server, player -> server.execute(() -> DatabaseConnections.switched(player)));
    }

    @SubscribeEvent
    public static void bake(ServerStartedEvent event) {
        ServerBackend.getInstance().function(new CallIdentity.SystemIdentity() {}, BakeBackend.KEY);
        ServerAccountManager.Lifecycle.restore();
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void stopping(ServerStoppingEvent event) {
        DatabaseConnections.close();
        // 此时主世界仍可用，Minecraft 随后会执行最后一次世界保存。
        ServerAccountManager.Lifecycle.stopping();
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void stop(ServerStoppedEvent event) {
        DatabaseConnections.close();
        ServerAccountManager.Lifecycle.stop();
    }

    @EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
    public static final class Client {
        private Client() {}

        @SubscribeEvent
        public static void setup(FMLClientSetupEvent event) {
            event.enqueueWork(() -> ClientManager.Lifecycle.start(Minecraft.getInstance()));
        }

        @SubscribeEvent(priority = EventPriority.NORMAL)
        public static void shutdown(GameShuttingDownEvent event) {
            ClientManager.Lifecycle.stop();
        }
    }
}

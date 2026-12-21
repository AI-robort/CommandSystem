package org.blackhuhu.commandsystem.event.control_pack;

import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.OnDatapackSyncEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.subsystem.control_pack.PackIndex;

@EventBusSubscriber(modid = Commandsystem.MODID)
final class ServerPackEvents {
    private ServerPackEvents() {}

    @SubscribeEvent(priority = EventPriority.LOWEST)
    private static void start(ServerStartingEvent event) {
        PackIndex.reload(ServerAccountManager.getInstance().getSystemAccount(), event.getServer().getResourceManager());
    }

    @SubscribeEvent
    private static void reload(OnDatapackSyncEvent event) {
        // 单个玩家登录也触发同步，不应重建本端索引。
        if (event.getPlayer() == null)
            PackIndex.reload(ServerAccountManager.getInstance().getSystemAccount(),
                    event.getPlayerList().getServer().getResourceManager());
    }
}

package org.blackhuhu.commandsystem.event.file_save;

import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.OnDatapackSyncEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.subsystem.file_save.FileRegistryImpl;

@EventBusSubscriber(modid = Commandsystem.MODID)
final class ServerFileEvents {
    private ServerFileEvents() {}

    @SubscribeEvent(priority = EventPriority.LOWEST)
    private static void start(ServerStartingEvent event) {
        FileRegistryImpl.of(ServerAccountManager.getInstance().getSystemAccount()).reload(event.getServer().getResourceManager());
    }

    @SubscribeEvent
    private static void reload(OnDatapackSyncEvent event) {
        // 单个玩家登录也触发同步，不应重建本端索引。
        if (event.getPlayer() == null)
            FileRegistryImpl.of(ServerAccountManager.getInstance().getSystemAccount())
                    .reload(event.getPlayerList().getServer().getResourceManager());
    }
}

package org.blackhuhu.commandsystem.event.file_save;

import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.subsystem.file_save.FileRegistryImpl;

/** 客户端资源管理器和内置服务端的数据包管理器分开持有。 */
@EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
final class ClientFileEvents {
    private ClientFileEvents() {}

    // 首次资源加载也经过这里。FMLClientSetupEvent 只负责启动数据库，避免同一轮执行两遍 Config。
    @SubscribeEvent
    private static void listen(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener((ResourceManagerReloadListener) resources ->
                FileRegistryImpl.of(ClientManager.getInstance().getSystemAccount()).reload(resources));
    }
}

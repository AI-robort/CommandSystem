package org.blackhuhu.commandsystem.event.control_pack;

import net.minecraft.client.Minecraft;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.subsystem.control_pack.PackIndex;

/** 客户端资源管理器和内置服务端的数据包管理器分开持有。 */
@EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
final class ClientPackEvents {
    private ClientPackEvents() {}

    @SubscribeEvent(priority = EventPriority.LOWEST)
    private static void start(FMLClientSetupEvent event) {
        event.enqueueWork(() -> PackIndex.reload(ClientManager.getInstance().getSystemAccount(),
                Minecraft.getInstance().getResourceManager()));
    }

    @SubscribeEvent
    private static void listen(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener((ResourceManagerReloadListener) resources ->
                PackIndex.reload(ClientManager.getInstance().getSystemAccount(), resources));
    }
}

package org.blackhuhu.commandsystem.event.gui_vm;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.event.GameShuttingDownEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.gui_vm.GuiRegistryImpl;

/** 注册表随客户端启停，切换世界时保留已装配的工厂。 */
@EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
public final class ClientGuiEvents {
    private ClientGuiEvents() {}

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    private static void setup(FMLClientSetupEvent event) {
        event.enqueueWork(GuiRegistryImpl.Lifecycle::start);
    }

    @SubscribeEvent
    private static void shutdown(GameShuttingDownEvent event) {
        GuiRegistryImpl.Lifecycle.stop();
    }
}

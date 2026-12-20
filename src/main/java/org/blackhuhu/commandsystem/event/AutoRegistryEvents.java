package org.blackhuhu.commandsystem.event;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLConstructModEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.AutoRegistry;

@EventBusSubscriber(modid = Commandsystem.MODID)
public final class AutoRegistryEvents {
    private AutoRegistryEvents() {
    }

    @SubscribeEvent
    public static void onConstruct(FMLConstructModEvent event) {
        // 等所有模组完成并行构造，再按顺序登记规则、扫描注解。
        event.enqueueWork(AutoRegistry::init);
    }
}

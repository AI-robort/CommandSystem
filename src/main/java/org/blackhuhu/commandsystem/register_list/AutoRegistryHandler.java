package org.blackhuhu.commandsystem.register_list;

import org.blackhuhu.commandsystem.api.AutoRegistry;
import org.blackhuhu.commandsystem.api.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.backend.Command;
import org.blackhuhu.commandsystem.api.data.codec.RegisterDataCodec;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.bridge.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.gui_vm.RegisterGuiModule;
import org.blackhuhu.commandsystem.api.gui_vm.RegisterRenderLayer;

import java.util.Map;

/** 集中登记注解与处理器的对应关系，扫描由构造事件统一触发。 */
public final class AutoRegistryHandler {
    private AutoRegistryHandler() {
    }

    public static void registerAll() {
        AutoRegistry.registerVersionedHandler(RegisterDataCodec.class, DataObjectTypeRegister::onScan, null);
        AutoRegistry.registerVersionedHandler(BackendMethod.class, BackendMethodRegister::onScan,
                Map.of(Command.class, BackendMethodRegister::registerCommands));
        AutoRegistry.registerVersionedHandler(RegisterDatabase.class, DatabaseMethodRegister::onScan,
                Map.of(DataGetter.class, DatabaseMethodRegister::registerGetters,
                        RegisterDataHandle.class, DatabaseMethodRegister::registerHandles,
                        Bake.class, DatabaseMethodRegister::registerBakeMethods));
        AutoRegistry.registerVersionedHandler(RegisterGuiModule.class, GuiMethodRegister::onScan, null);
        AutoRegistry.registerVersionedHandler(RegisterRenderLayer.class, GuiMethodRegister::onScan, null);
    }
}

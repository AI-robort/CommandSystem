package org.blackhuhu.commandsystem.register_list;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.AutoRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation.RegisterBackend;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation.RegisterCommand;
import org.blackhuhu.commandsystem.api.data.codec.RegisterDataCodec;
import org.blackhuhu.commandsystem.api.database.file.RegisterFileCodec;
import org.blackhuhu.commandsystem.api.gui_vm.RegisterRenderLayer;
import org.blackhuhu.commandsystem.api.subsystem.file_web.RegisterFileWebParser;
import org.blackhuhu.commandsystem.api.subsystem.file_save.RegisterFileModule;
import org.blackhuhu.commandsystem.api.subsystem.lua.RegisterLuaFunction;
import org.blackhuhu.commandsystem.api.subsystem.lua.RegisterLuaHost;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDatabase;

import java.util.Map;

/** 集中登记注解与处理器的对应关系，扫描由构造事件统一触发。 */
public final class AutoRegistryHandler {
    private AutoRegistryHandler() {
    }

    public static void registerAll() {
        AutoRegistry.registerVersionedHandler(RegisterDataCodec.class, DataObjectTypeRegister::onScan, null);
        AutoRegistry.registerVersionedHandler(RegisterFileCodec.class, FileCodecRegister::onScan);
        var database = new DatabaseRegistration();
        AutoRegistry.registerVersionedHandler(RegisterFileWebParser.class, database::webParser);
        AutoRegistry.registerVersionedHandler(RegisterFileModule.class, FileModuleRegister::onScan,
                database.fileMembers());
        AutoRegistry.registerVersionedHandler(RegisterDatabase.class, database::storage, database.storageMembers());
        AutoRegistry.registerVersionedHandler(RegisterDataHandle.class, database::handle);
        var lua = new LuaFunctionRegister();
        AutoRegistry.registerVersionedHandler(RegisterLuaHost.class, lua::scan,
                Map.of(RegisterLuaFunction.class, lua::collect));
        AutoRegistry.registerVersionedHandler(RegisterBackend.class, BackendMethodRegister::onScan,
                Map.of(RegisterCommand.class, BackendMethodRegister::onMembers));
        AutoRegistry.registerVersionedHandler(RegisterRenderLayer.class, GuiMethodRegister::onScan);
        HtmlMethodRegister.registerAll();
    }
}

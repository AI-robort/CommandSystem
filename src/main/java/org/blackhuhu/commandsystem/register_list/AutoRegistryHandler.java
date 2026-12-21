package org.blackhuhu.commandsystem.register_list;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.AutoRegistry;
import org.blackhuhu.commandsystem.api.backend.RegisterBackend;
import org.blackhuhu.commandsystem.api.backend.RegisterCommand;
import org.blackhuhu.commandsystem.api.data.codec.RegisterDataCodec;
import org.blackhuhu.commandsystem.api.database.file.RegisterFileCodec;
import org.blackhuhu.commandsystem.api.database.handle.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.database.registry.RegisterDatabase;
import org.blackhuhu.commandsystem.api.subsystem.file_save.RegisterFileModule;

import java.util.Map;

/** 集中登记注解与处理器的对应关系，扫描由构造事件统一触发。 */
public final class AutoRegistryHandler {
    private AutoRegistryHandler() {
    }

    public static void registerAll() {
        AutoRegistry.registerVersionedHandler(RegisterDataCodec.class, DataObjectTypeRegister::onScan, null);
        AutoRegistry.registerVersionedHandler(RegisterFileCodec.class, FileCodecRegister::onScan);
        AutoRegistry.registerVersionedHandler(RegisterFileModule.class, FileModuleRegister::onScan);
        AutoRegistry.registerVersionedHandler(RegisterDatabase.class, DatabaseRegister.FACTORIES);
        AutoRegistry.registerVersionedHandler(RegisterDataHandle.class, DatabaseRegister.HANDLES);
        AutoRegistry.registerVersionedHandler(RegisterBackend.class, BackendMethodRegister::onScan,
                Map.of(RegisterCommand.class, BackendMethodRegister::onMembers));
    }
}

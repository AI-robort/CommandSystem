package org.blackhuhu.commandsystem.register_list;

import org.blackhuhu.commandsystem.api.AutoRegistry;
import org.blackhuhu.commandsystem.api.data.codec.RegisterDataCodec;
import org.blackhuhu.commandsystem.api.database.file.RegisterFileCodec;

/** 集中登记注解与处理器的对应关系，扫描由构造事件统一触发。 */
public final class AutoRegistryHandler {
    private AutoRegistryHandler() {
    }

    public static void registerAll() {
        AutoRegistry.registerVersionedHandler(RegisterDataCodec.class, DataObjectTypeRegister::onScan, null);
        AutoRegistry.registerVersionedHandler(RegisterFileCodec.class, FileCodecRegister::onScan);
    }
}

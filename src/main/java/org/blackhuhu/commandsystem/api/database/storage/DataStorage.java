package org.blackhuhu.commandsystem.api.database.storage;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.module.Module;

import java.util.function.Supplier;

/** 业务存储自行提供读取、写入和可选的下属工厂，实例生命周期由本表管理。 */
public interface DataStorage extends Module {
    /** 在本实例初始化成功后查找直属工厂。没有对应下级时返回 null。 */
    default Supplier<? extends DataStorage> childFactory(String key) {
        return null;
    }
}

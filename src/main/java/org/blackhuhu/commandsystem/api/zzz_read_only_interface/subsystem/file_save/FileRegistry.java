package org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save;

public interface FileRegistry {
    /** 在本端登记一个有无参构造器的具体模块类。登记时不构造实例。 */
    void register(String key, Class<? extends FileModule> type);

    /** 只查本层注册键，不解析文件路径，不触发初始化。 */
    boolean has(String key);
}


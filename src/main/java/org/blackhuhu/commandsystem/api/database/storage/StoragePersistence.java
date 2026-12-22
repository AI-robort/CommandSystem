package org.blackhuhu.commandsystem.api.database.storage;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;

import java.util.Optional;

/** 按需读档。可恢复状态由业务在变更时通过 StorageContext.node() 主动提交。 */
public interface StoragePersistence {
    /** 仅在本次 load 内使用。缺少存档或配置文件时返回空，读取失败时抛出异常。 */
    interface Reader {
        /** 仅逻辑服务端有世界存档。 */
        boolean hasWorld();

        /** 当前账号和完整存储键路径对应的世界数据。客户端调用抛出 IllegalStateException。 */
        Optional<DataObject> world();

        /** 本端、本表配置目录下的相对文件名，例如 controls/keys.json。 */
        Optional<DataObject> config(String file);
    }

    /** 模块自行选择读取世界、配置文件或两者。初始化失败的实例不会发布。 */
    default void load(Reader reader) {
        if (reader.hasWorld()) reader.world().ifPresent(this::load);
    }

    /** 兼容只用世界存档的模块。覆盖 load(Reader) 后由该重载全权处理。 */
    default void load(DataObject data) {}
}

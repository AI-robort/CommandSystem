package org.blackhuhu.commandsystem.api.database.storage;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;

import java.util.Optional;

/**
 * 模块选择运行状态中可恢复的字段并保存，加载时重建运行期对象。
 * 普通保存只采集当前快照，不能停止任务或释放实例。
 */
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

    /** 仅在本次 save 内使用。未写入的目标保留原值。 */
    interface Writer {
        /** 仅逻辑服务端有世界存档。 */
        boolean hasWorld();

        /** 写入当前账号、本节点的世界数据。客户端不能写世界。 */
        void world(DataObject data);

        /** 文件名相对于本端、本表的配置目录，格式由已注册的后缀写入器决定。 */
        void config(String file, DataObject data);
    }

    /** 模块自行选择读取世界、配置文件或两者。初始化失败的实例不会发布。 */
    default void load(Reader reader) {
        if (reader.hasWorld()) reader.world().ifPresent(this::load);
    }

    /** 模块自行选择写入目标和字段。普通保存也会调用，不能在此销毁实例。 */
    default void save(Writer writer) {
        if (!writer.hasWorld()) return;
        var data = save();
        if (data != null) writer.world(data);
    }

    /** 兼容只用世界存档的模块。覆盖 load(Reader) 后由该重载全权处理。 */
    default void load(DataObject data) {}

    /**
     * 兼容只用世界存档的模块。覆盖 save(Writer) 后由该重载全权处理。
     * 返回 null 表示不写入，保留上次快照。返回空对象可明确覆盖旧值。
     * 账号与各级存储键由数据表确定，模块只负责自己的字段。
     */
    default DataObject save() { return null; }
}

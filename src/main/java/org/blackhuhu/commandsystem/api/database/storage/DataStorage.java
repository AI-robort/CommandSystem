package org.blackhuhu.commandsystem.api.database.storage;

import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.module.Module;

import java.util.Optional;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** 业务存储自行提供读取、写入和可选的下属工厂，实例生命周期由本表管理。 */
public interface DataStorage extends Module {
    /** 需要管理直属存储的父节点在首次 init 前取得所属表和本节点的释放入口。 */
    interface Parent extends DataStorage {
        void attach(DataTable table, Predicate<String> releaseChild);
    }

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

    /** 只需要初值或手动更新的模块可继续覆盖此方法。 */
    @Override default void init(DataObject data) {}

    /**
     * 数据表在首次创建、释放后重建和手动更新时调用。默认只交付初值。
     * 需要恢复状态的模块可在此方法内自行决定是否及何时执行 load.run()。
     * 仅新建实例时回调会进入 load(Reader)，手动更新已加载实例时不重新读档。
     * 回调限本次同步初始化期间使用，重复执行不会重复读档。
     */
    default void init(DataObject data, Runnable load) {
        init(data);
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

    /** 在本实例初始化成功后查找直属工厂。没有对应下级时返回 null。 */
    default Supplier<? extends DataStorage> childFactory(String key) {
        return null;
    }
}

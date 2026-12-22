package org.blackhuhu.commandsystem.api.database.storage;

import org.blackhuhu.commandsystem.api.Context;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.module.Module;

import java.util.function.Predicate;
import java.util.function.Supplier;

/** 账号表管理实例和已提交的节点快照。存储负责业务、按需读档和运行任务。 */
public interface DataStorage extends Module, StoragePersistence, StorageLifecycle {
    /** 需要管理直属存储的父节点在首次 init 前取得所属表和本节点的释放入口。 */
    interface Parent extends DataStorage {
        void attach(DataTable table, Predicate<String> releaseChild);
    }

    /** 模块统一入口。由数据表装配的实例会收到提供节点的 StorageContext。 */
    @Override default void init(Context context) {
        if (context instanceof StorageContext storage) init(storage);
        else init(context.data());
    }

    /** 新存储可直接覆盖此入口。旧存储按原有重载逐级转交，只执行一次。 */
    default void init(StorageContext context) {
        init(context.data(), context::load);
    }

    /** 只需要初值或手动更新的模块可继续覆盖此方法。 */
    default void init(DataObject data) {}

    /**
     * 数据表在首次创建、释放后重建和手动更新时调用。默认只交付初值。
     * 需要恢复状态的模块可在此方法内自行决定是否及何时执行 load.run()。
     * 仅新建实例时回调会进入 load(Reader)，手动更新已加载实例时不重新读档。
     * 回调限本次同步初始化期间使用，重复执行不会重复读档。
     */
    default void init(DataObject data, Runnable load) {
        init(data);
    }

    /** 满足通用 Module 契约。数据库不调用此方法，最终快照在 stop 完成前提交。 */
    @Override default void saveOnRelease() {}

    /** 在本实例初始化成功后查找直属工厂。没有对应下级时返回 null。 */
    default Supplier<? extends DataStorage> childFactory(String key) {
        return null;
    }
}

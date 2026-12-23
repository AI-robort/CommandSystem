package org.blackhuhu.commandsystem.api.database.storage;

import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.module.Module;

/**
 * 每个逻辑端按完整注册路径共享一个实例。实例只保留公共资源，不能缓存某个账号或桥的节点。
 * 多个账号可能并发调用同一实例。私有快照和运行中的 Java 对象分别归该账号节点管理。
 */
public interface DataStorage extends Module, StorageLifecycle {
    /** 本端共享的文件注册表。 */
    String FILE_REGISTRY = "fileRegistry";

    /** 本路径的 {@link ModuleChildren}，可在 init 中取得并用于向直属子模块分派调用。 */
    String CHILDREN = "children";

    /** 本路径的 {@link StorageChanges}，负责公共数据和静态烘焙依赖。 */
    String CHANGES = "changes";

    /** 本端的资源根清单和静态文件引用入口 {@link org.blackhuhu.commandsystem.api.database.file.BuildReader}。 */
    String BUILD_READER = "buildReader";

    /** 首次使用时初始化一次公共资源。失败的实例不发布。 */
    @Override default void init(DataObject shared) {}

    /** 本账号首次绑定或释放后重建。需要恢复时直接读取 node.get() 或 node.getConfig(...)。 */
    default void load(DataNode node, DataObject initial) { update(node, initial); }

    /** 手动更新只作用于指定账号。传入业务字段副本，保留本地 Java 引用。 */
    default void update(DataNode node, DataObject data) {}

    /** 表统一保存节点快照。 */
    @Override default void saveOnRelease() {}

    /** 账号分支由所属表释放，共享实例不代替某个账号执行释放。 */
    @Override default boolean release(String key) { return false; }

    /** 本端首次使用该子键时取得下级共享实例。 */
    default DataStorage child(String key) { return null; }
}

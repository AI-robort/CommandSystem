package org.blackhuhu.commandsystem.api.database.table;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.database.bridge.BridgeFactory;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.module.Module;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.PermissionBridge;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

/** 管理一个账号的存储树，统一保存各实例通过 DataNode 提交的快照。授权和调用者归本次签发所有。 */
public interface DataTable extends Module {
    /** 本端根目录的模块声明。访问注册表不加载根目录或任何账号的文件模块。 */
    FileRegistry fileRegistry();

    /** 取得本端共享实例，同时完成本表该路径的节点绑定。 */
    CompletionStage<DataStorage> getDataStorage(String key);

    /** 供持有该表的本地管理代码使用。需要对外签发操作时使用 bridges，由权限桥传入受限节点。 */
    CompletionStage<DataNode> getDataNode(String key);

    /** 仅本表当前已绑定的实例。 */
    List<DataStorage> getInstance();

    /** 本表是否仍持有这个节点。 */
    boolean owns(DataNode node);

    /** 仅释放本表路径下的分支，不销毁其他账号正在使用的共享实例。 */
    boolean release(String root, String... children);

    /** 复用本端存储实例，同一次签发可以从多个工厂选择操作。 */
    <T extends DataStorage> BridgeFactory<T> bridges(String storageKey, Class<T> type);

    /** 按业务返回键组合本次句柄。空映射表示拒绝。 */
    DataHandle handle(Map<String, ? extends PermissionBridge> bridges);

    /** 等待本项在途调用结束后再次初始化。未加载时只记录最新初值。 */
    CompletionStage<Void> update(String storageKey, DataObject data);

    /** 外部业务提交变更后通知本项及下属项的读取桥。 */
    void markDirty(String storageKey);

    /** 公共数据变更，通知本端依赖该路径的所有账号。桥内只在本次提交成功后发出。 */
    void markSharedDirty(String storageKey);

    UUID getAccount();
}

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

    /**
     * 本表按键持有加载任务和初始化成功的存储实例。首次访问时通过注册表创建并初始化，
     * 同表同键的所有句柄共享本次加载，后续访问复用同一实例。不同表各自管理实例。
     * 已就绪时返回已完成的结果，创建或初始化失败时异常完成。
     */
    CompletionStage<DataStorage> getDataStorage(String key);

    /** 返回本表中当前已实例化的数据存储对象。 */
    List<DataStorage> getInstance();

    /** 沿用本表的存储实例，同一次签发可以从多个工厂选择操作。 */
    <T extends DataStorage> BridgeFactory<T> bridges(String storageKey, Class<T> type);

    /** 按业务返回键组合本次句柄。空映射表示拒绝。 */
    DataHandle handle(Map<String, ? extends PermissionBridge> bridges);

    /** 等待本项在途调用结束后再次初始化。未加载时只记录最新初值。 */
    CompletionStage<Void> update(String storageKey, DataObject data);

    /** 兼容直接传入按存储键分组的初值。 */
    default void init(DataObject data) { init(() -> data); }

    /** 外部业务提交变更后通知本项及下属项的读取桥。 */
    void markDirty(String storageKey);

    UUID getAccount ();
}

package org.blackhuhu.commandsystem.api.database.table;

import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.module.Module;

import java.util.List;
import java.util.concurrent.CompletionStage;

/**
 * 《数据库.md》构建依赖图 · 第三批 · 数据表方法（{@code dataTable}）。
 * 第二批先声明句柄所需的数据表类型。第三批依赖数据库注册表和数据保存方法，供句柄实现和服务端账号管理使用。
 */
public interface DataTable extends Module {
    /**
     * 本表按键持有加载任务和初始化成功的存储实例。首次访问时通过注册表创建并初始化，
     * 同表同键的所有句柄共享本次加载，后续访问复用同一实例。不同表各自管理实例。
     * 已就绪时返回已完成的结果，创建或初始化失败时异常完成。
     */
    CompletionStage<DataStorage> getDataStorage(String key);

    /** 返回本表中当前已实例化的数据存储对象。 */
    List<DataStorage> getInstance();
}

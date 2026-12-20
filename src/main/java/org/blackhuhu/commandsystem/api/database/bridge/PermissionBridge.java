package org.blackhuhu.commandsystem.api.database.bridge;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.table.DataTable;

import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;

/**
 * 签发时记录目标数据表、存储键和未绑定实例的方法引用，立即返回包装，不触发加载。
 * 每次签发独立持有授权和脏标记。存储实例和加载任务由数据表管理，包装不缓存它们。
 */
public interface PermissionBridge extends DataBridge {
    /**
     * 核验授权和目标表后，通过 {@link DataTable#getDataStorage(String)} 异步预加载。
     * 实例和目标桥就绪后完成，不执行业务方法，也不向调用方暴露实例。
     *
     * @return 仅表示就绪状态的异步结果，授权失效、加载失败或实例类型不匹配时异常完成
     */
    CompletionStage<Void> prepare();

    /**
     * 立即返回涵盖准备和业务执行的异步结果，调用方无需先调用 {@link #prepare()}。
     * 先检查本次请求的权限，再按需查询缓存。命中有效缓存时跳过准备。
     * 需要执行原始桥时，通过 {@link DataTable#getDataStorage(String)} 异步取得存储实例。
     * 实例和目标桥就绪后复核授权，再用该实例和本次参数执行目标方法。
     * 加载失败时不执行原始桥，本次调用异常完成。
     *
     * <p>写入提交前和结果交付前都要复核授权。任何阶段授权失效（包括准备期间），
     * 均以带有重新申请句柄错误码的 {@link DataObject} 完成本次调用。
     */
    @Override
    CompletionStage<DataObject> call(DataObject data);

    /** 返回本桥脏标记的只读视图。每次调用 {@link BooleanSupplier#getAsBoolean()} 只查询当前状态，不置净。 */
    BooleanSupplier getDirtyMark();
}

package org.blackhuhu.commandsystem.api.gui_vm;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.data_base_client.ClientDatabaseRegistry;
import org.blackhuhu.commandsystem.api.module.Module;

import java.util.Optional;

/**
 * 一种渲染层在客户端数据库中的业务数据。每个层按自己的渲染层键使用
 * {@link RegisterDatabase} 在客户端独立登记，通过
 * {@link ClientDatabaseRegistry#get} 按层键取得本接口。同层的多个界面共用存储模块，
 * 各自的记录按 {@link RenderContext#guiVmId()} 隔离。
 *
 * <p>所有操作都接收原始上下文。编号用于查找记录，读写和清理还须核对上下文身份。
 * 不接受业务字段提供的界面编号，也不保存 GuiVM、渲染层实例、画笔或 Lua 对象。
 * 记录只在该界面的生命周期内有效，不能跨界面恢复。
 *
 * <p>以下操作在客户端渲染线程执行。异步结果必须携带原上下文回到该线程再提交。
 * 所有必填参数为 null 时抛出 {@link NullPointerException}。
 *
 * <p>文件装配热更新时，候选层的绑定与已发布记录隔离。同一层键在本次构造成功前不能
 * 覆盖旧记录。发布后同一界面的有效视图都能按层键访问当前记录。发布或回滚后的清理
 * 必须核对来源视图和记录归属，不能仅按相同的 guiVmId 删除另一版数据。
 */
public interface RenderLayerStore extends Module {
    /**
     * 层工厂在创建期间绑定初始数据。此时 GuiVM 尚未开放指令入口，
     * 记录只供本次构造持有，全部层成功后才允许通过 {@link #read} 和 {@link #submit} 访问。
     * 同一存储中不得覆盖仍被占用的界面键。
     *
     * @throws IllegalStateException 重复绑定或已有记录占用该键
     */
    void attach(RenderContext context, DataObject initial);

    /**
     * 读取本层最近一次提交的完整快照。可选的 dirty 与读取同时登记，存储只弱持有该标记。
     * 来源已失效、身份不匹配、该界面没有装入本层或记录不存在时，返回空且不登记监听。
     *
     * @param context 由层工厂取得或由客户端本地指令隐式注入的来源
     * @param dirty 目标层持有的置脏标记，传 null 表示只读一次
     */
    Optional<DataObject> read(RenderContext context, DirtyMarkTransfer dirty);

    /**
     * 在同一次提交中复核来源仍开放、目标层已装入且记录仍属于该上下文。
     * 通过后替换本层的业务快照，内容变化时在提交完成后通知相应标记。
     * 失效或缺层时不创建记录，不通知，不回退到其他界面。
     *
     * @return 已接受本次提交时为 true，含内容相同的重复提交。目标不可用时为 false
     */
    boolean submit(RenderContext context, DataObject data);

    /**
     * 层关闭或创建回滚时删除本上下文的记录并撤销监听。此时上下文可以已失效。
     * 重复调用安全，旧上下文不能清理后来复用同一编号的界面。
     */
    void detach(RenderContext context);
}

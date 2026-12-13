package org.blackhuhu.commandsystem.api.gui_vm;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry;
import org.blackhuhu.commandsystem.api.backend.Command;

import java.util.concurrent.CompletionStage;

/**
 * 一个 GuiVM 从创建到关闭共用的渲染上下文。宿主为每个界面创建一份，交给该界面的每个
 * {@link RenderLayer.Factory}。更换前台界面、切换输入目标或开始下一帧都不会改变其归属。
 *
 * <p>例如 A、B 都有 HTML 层和弹窗层。A 的 HTML 层调用
 * {@code context.execute("popup show 42")} 时，后端按指令找到弹窗处理方法，
 * 并将 A 的上下文注入该方法。处理方法按目标层键 top_popup 取得客户端的
 * {@link RenderLayerStore}，使用注入的上下文提交弹窗数据。存储通过 {@link #hasLayer}
 * 和 {@link #guiVmId()} 确认目标属于 A。即使 B 在前台，也不能改投 B。
 *
 * <p>异步调用保留发起时的上下文。提交界面变更时须回到客户端渲染线程，
 * 在同一次操作中复核目标层并写入。关闭后即使编号被复用，旧上下文也永远失效。
 * 支持 {@link Command.Watch} 的上下文对每条回执复核原界面，开始关闭时取消全部监听。
 */
public interface RenderContext {
    /** 与所属 {@link GuiVM#id()} 相同的本地实例键。编号可回收，单独持有编号不授予读写权限。 */
    int guiVmId();

    /** 全部层构造成功后生效，开始关闭或创建失败时失效。允许异步查询。 */
    boolean isOpen();

    /**
     * 只检查该界面实际装入的层，忽略输入激活状态。允许异步查询，结果仅反映查询时刻。
     *
     * @param key {@link RegisterRenderLayer#key()} 声明的层键
     * @return 上下文有效且该层已装入时为 true
     * @throws NullPointerException 层键为 null
     * @throws IllegalArgumentException 层键为空白
     */
    boolean hasLayer(String key);

    /**
     * 通过后端发出指令。宿主隐式绑定本上下文，调用者无需填写界面键。
     * 同一界面的跨层消息由客户端本地 {@link Command} 处理。指令文本、业务字段和
     * 网络请求均不能指定或覆盖来源界面。跨端调用只在客户端保留上下文。
     *
     * @param input 与 {@link BackendRegistry#execute(String)} 相同的指令文本
     * @return 后端的统一异步回执。上下文尚未生效或已失效时返回
     *         {@link BackendRegistry.Code#UNAVAILABLE}，不调用指令方法
     */
    CompletionStage<DataObject> execute(String input);
}

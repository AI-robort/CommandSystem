package org.blackhuhu.commandsystem.api.gui_vm.input;

import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.gui_vm.RenderLayer;

/**
 * 支持行为键的渲染层。可由 HTML、弹窗或其他层独立实现。旧层仍接收原有物理输入。
 * 在 {@link GuiVM} 安装非空按键表后，键盘按下、松开与鼠标按下、松开、移动、拖动
 * 统一交给本入口。字符输入和滚轮继续走原接口。
 */
public interface GuiKeyTarget extends RenderLayer {
    /**
     * 仅在客户端主线程调用。层可为双击或长按保留操作，按 TICK 推进，并在 CANCEL 时
     * 撤回捕获和延迟确认。取消也必须能交给刚失去输入资格的原层。
     * 接收层自行处理未改绑的默认事件，GuiVM 不再为同一输入调用第二次原始方法。
     *
     * @param input 物理键与按下时匹配的行为键快照
     * @return 已消费或正在等待确认时为 true。false 将决定权交还宿主，不能穿透到下层。
     *         TICK 和 CANCEL 的返回值忽略
     */
    boolean onKeyInput(GuiKeyInput input);
}

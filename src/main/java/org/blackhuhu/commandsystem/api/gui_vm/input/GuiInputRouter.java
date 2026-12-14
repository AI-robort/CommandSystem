package org.blackhuhu.commandsystem.api.gui_vm.input;

import java.util.List;
import java.util.function.UnaryOperator;

/**
 * GuiVM 交给当前激活层的同步投递入口。仅在本次 onInput 内有效，不可缓存或跨线程使用。
 * 层只描述目标。单击、双击、长按、组合条件、拖动移交和终态均由 GuiVM 处理。
 */
public interface GuiInputRouter {
    /**
     * 同一帧至多调用一次。两条链均由近到远，允许为空。鼠标只采用当前命中链，
     * 键盘还可沿焦点链补充候选。共同目标只访问一次。
     * GuiVM 将确认的行为帧交给目标的 {@link GuiKeyTarget#action} 处理方法。
     * 没有接手或等待确认的绑定行为时才调用 defaults，TICK 和 CANCEL 不触发默认行为。
     * 默认处理方法只在本次调用中有效。绑定处理方法在操作结束或重新映射前有效。
     *
     * @return 已消费或等待确认时为 true
     */
    boolean dispatch(List<? extends GuiKeyTarget> pointer, List<? extends GuiKeyTarget> focus,
                     GuiActionHandler defaults);

    /** 仅该层本轮激活期间有效的控制入口。可以保留到失焦或换层，过期后操作无效。 */
    Control control();

    /** 渲染层在主线程报告目标的生命周期变化，GuiVM 仅处理本层关联的操作。 */
    interface Control {
        /**
         * 新版本发布后、旧目标释放前调用。传入旧目标，返回同一身份的新目标。
         * 已移除、禁用或更换实例的目标返回 null，已接手的行为在旧目标上收到一次 CANCEL。
         */
        void remap(UnaryOperator<GuiKeyTarget> replacement);

        /** 主动停用或关闭层时撤回捕获和延迟确认。同一操作不会重复取消。 */
        void cancel();
    }
}

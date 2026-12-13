package org.blackhuhu.commandsystem.api.sub_system.html.tree.render;

/**
 * 组件的静态绘制声明：职责键、共享方法键与激活条件，不是绘制快照。
 *
 * <p>候选可随模板复用，不持有运行期 Node、读取口或值闭包。更新器按职责键绑定
 * 当前实例的数据来源与注册顺序，形成 RenderSlot；未变化的候选和绑定继续复用。
 */
public interface SlotDraft {

    /** 职责键，不为 null、不为空。 */
    String key();

    /** 已注册的共享渲染方法键，不为 null、不为空。 */
    String renderKey();

    /** 激活条件，不为 null；无状态限定使用 RenderCondition.ALWAYS。 */
    RenderCondition condition();
}

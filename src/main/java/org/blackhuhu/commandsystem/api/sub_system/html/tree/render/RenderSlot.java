package org.blackhuhu.commandsystem.api.sub_system.html.tree.render;

import org.blackhuhu.commandsystem.api.sub_system.html.tree.data.ValueSource;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

/**
 * 节点自己的有序绘制项。更新帧按 renderKey 绑定注册表中的共享方法，候选树封存前
 * 固定本节点的值、CSS 结果和激活条件。渲染时直接调用该引用，不再查表或创建绘制闭包。
 *
 * <p>同一个绘制键在多个节点与新旧树中引用同一份无状态方法。
 * 槽内容未变时沿用原槽。某项数据变化只替换该项快照及必要的槽引用，
 * 同一节点的其他槽、未变化的样式与几何继续共享。
 */
public interface RenderSlot extends SlotDraft {

    /** 本节点内的职责键，不为 null、不为空；同键的条件项共享职责位。 */
    @Override String key();

    /** HtmlRegister 的共享渲染方法键，不为 null、不为空，不是节点或业务对象的键。 */
    @Override String renderKey();

    /** 注册顺序，数值小的先画；同职责键的各条件项必须相同。 */
    int priority();

    /** 与 {@link #renderKey()} 对应的唯一共享方法引用。缺少对应方法时不能发布该批次。 */
    RenderMethod method();

    /** 本版不可变的绘制快照。条件命中后由共享方法读取，帧不预取。 */
    ValueSource.Snapshot source();

    /** 当前项的激活条件，不为 null；无状态限定使用 RenderCondition.ALWAYS。 */
    @Override RenderCondition condition();

    /**
     * 本项上次成功完成更新所采用的来源版本，只读、不为 null。
     * 候选只暂存实际取到的版本，整页成功切换后才确认。绘制不比较版本或补更新。
     * 该检查点不要求值变化时重建本项，也不充当当前激活状态。
     */
    Stamp applied();
}

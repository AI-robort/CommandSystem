package org.blackhuhu.commandsystem.api.html.tree.render;

import org.blackhuhu.commandsystem.api.html.tree.data.ValueSource;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

/**
 * 一个节点私有的绘制项。更新时完成方法绑定和排序，绘制时按状态判定，仅命中时读取来源。
 * 同一职责键可声明多项状态条件，所有项共用该键的优先级。
 */
public interface RenderSlot extends SlotDraft {
    /** 数值小的先画。 */
    int priority();

    /** 跨节点共享的无状态方法。 */
    RenderMethod method();

    /** 本项的只读数据来源。 */
    ValueSource source();

    /** 本次发布所采纳的来源版本。绘制不推进此戳。 */
    Stamp applied();
}

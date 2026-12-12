package org.blackhuhu.commandsystem.api.html.tree.data;

import org.blackhuhu.commandsystem.api.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

/**
 * 更新阶段为当前节点发布的只读来源。绘制时只取已发布的数据，不能调用 Lua、数据库或更新器。
 * 同一个来源的内容和样式在一次绘制中保持不变，其他节点、其他页面的私有数据与它隔离。
 */
public interface ValueSource {
    /** 原始字符串。null 表示无值，空串表示有值。 */
    String value();

    /** 可选的不可变绘制数据，和 value 共用内容版本。 */
    default Object payload() { return null; }

    /** 节点已求值的有效属性。 */
    default String property(String key) { return null; }

    /** 内容窗口相对本盒 frame 的位置。 */
    default RenderArea window() { return null; }

    /** 内容画布相对本盒 window 的位置。 */
    default RenderArea canvas() { return null; }

    /** 内容版本，在来源更新时推进。 */
    Stamp stamp();
}

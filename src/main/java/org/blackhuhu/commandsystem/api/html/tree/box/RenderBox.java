package org.blackhuhu.commandsystem.api.html.tree.box;

import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

import java.util.Map;

/** 节点或子作用域槽位的几何与排布输入。读取不触发布局，也不暴露作用域持有的资源。 */
public interface RenderBox {
    /** 相对父画布的边界，根使用屏幕坐标，尚未排布时返回 null。 */
    RenderArea frame();

    /** 直接父盒，入口没有父盒时返回 null。 */
    RenderBox parent();

    /** 样式与节点属性合并后的只读声明，键为小写，未声明的属性不填默认值。 */
    Map<String, String> values();

    /** 当前排布输入版本，滚动和单纯的绘制变化不推进版本。未追踪时返回 null。 */
    default Stamp layoutStamp() { return null; }

    /** 成功发布排布结果后才能置净。未提供版本追踪的盒子始终需要排布。 */
    default boolean layoutDirty() { return true; }
}

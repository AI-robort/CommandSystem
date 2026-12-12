package org.blackhuhu.commandsystem.api.html.tree.box;

import java.util.List;

/** 容器的子级可视区域与内容画布。子盒坐标相对画布原点，滚动仅需移动原点。 */
public interface ChildBoxes extends RenderBox {
    /** frame 内缩 padding 后的可视区域，与 frame 同坐标系，未排布时返回 null。 */
    RenderArea window();

    /**
     * x、y 为相对 window 左上角的偏移，w、h 为子内容尺寸，不含节点自身的绘制项。
     * 每个轴独立计算，小于窗口时居中，溢出时偏移限制在窗口尺寸减内容尺寸至 0 之间。
     */
    RenderArea canvas();

    /** 有序直接子盒。跨作用域的槽位仅提供边界，由对应作用域自行排布内部节点。 */
    List<? extends RenderBox> children();
}

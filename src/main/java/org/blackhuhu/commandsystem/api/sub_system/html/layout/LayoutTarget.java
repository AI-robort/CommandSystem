package org.blackhuhu.commandsystem.api.sub_system.html.layout;

import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.ChildBoxes;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;

/** 整页排布帧对候选容器的几何写入入口。已发布的容器只提供 ChildBoxes 读取面。 */
public interface LayoutTarget extends ChildBoxes {
    /**
     * 同次提交外框、可见窗口和内容画布，三者使用所属盒子的坐标约定。
     * 按各项实际几何值比较，未变化的区域保留原引用。整页重排也遵守此约定。
     */
    void layout(RenderArea frame, RenderArea window, RenderArea canvas);
}

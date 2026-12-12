package org.blackhuhu.commandsystem.api.html.layout;

import org.blackhuhu.commandsystem.api.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.html.tree.box.RenderBox;

/** 页面排布驱动器。只更新盒子几何，不触发脚本、内容重载或绘制。 */
@FunctionalInterface
public interface LayoutEngine {
    /**
     * 在确定的可用区域内排布本作用域。宽度约束从父级下传，自动高度在子盒完成后回填。
     * @param root 根容器
     * @param bounds 可用区域，宽高不得为负数
     */
    void layout(RenderBox root, RenderArea bounds);
}

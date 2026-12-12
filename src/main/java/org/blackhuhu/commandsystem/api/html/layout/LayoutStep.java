package org.blackhuhu.commandsystem.api.html.layout;

import org.blackhuhu.commandsystem.api.html.tree.box.RenderBox;

/** 可在多个盒子之间共享的无状态排布步骤。 */
@FunctionalInterface
public interface LayoutStep {
    /** 需要子尺寸时返回 true，子盒完成后从本步骤恢复。完成时返回 false。 */
    boolean apply(RenderBox box, LayoutPlan plan);
}

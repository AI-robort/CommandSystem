package org.blackhuhu.commandsystem.api.html.layout;

import org.blackhuhu.commandsystem.api.html.tree.box.RenderBox;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** 单个盒子在本次排布中的计划。步骤可共享，中间状态仅在本次排布有效。 */
public interface LayoutPlan {
    RenderBox box();
    List<LayoutStep> steps();
    int cursor();

    /** 由驱动器推进，完成后无操作。 */
    void advance();
    boolean done();

    /** 等待子尺寸回填的属性，步骤可增删。 */
    Set<String> pending();

    /** 供各步骤传递可用空间、测量结果和最终几何。 */
    Map<String, Object> scratch();
}

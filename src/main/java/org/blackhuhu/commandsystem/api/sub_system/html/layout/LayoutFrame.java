package org.blackhuhu.commandsystem.api.sub_system.html.layout;

import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderBox;

import java.util.Iterator;

/**
 * LayoutFrame —— 布局引擎处理一个盒子的栈帧，包含挂起的计划和未排布的子盒。
 * 整页的排布帧见 {@link org.blackhuhu.commandsystem.api.sub_system.html.tree.update.HtmlLayoutFrame}。
 *
 * <p>帧在节点需要子尺寸时压栈：父计划停在当前步骤，先排子；子全部完成后弹栈，
 * 恢复父计划。因此弹栈时帧内的子盒必然都已排布完成。
 */
public interface LayoutFrame {

    /** 挂起的计划，不为 null。 */
    LayoutPlan plan();

    /**
     * 尚未排布的子盒，按树顺序；包含普通子节点与 seam 槽位盒，不含更深的节点。
     *
     * <p>只读迭代，不复制；每取一个就排一个，取完即为“子盒都已排布”。
     */
    Iterator<? extends RenderBox> children();
}

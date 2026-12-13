package org.blackhuhu.commandsystem.api.sub_system.html.layout;

import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderBox;

/**
 * LayoutEngine —— 排布驱动器：编译计划、用栈执行、处理挂起与恢复。
 *
 * <p>一次 layout 从根开始，根的两个方向都必须有 definite 尺寸；随后按
 * {@link LayoutPlan} 的步骤执行：步骤要求子尺寸时挂起、压栈、先排子；
 * 子弹栈后恢复父计划，回填 {@code auto} 并继续。弹栈时子盒必然已排布完成。
 *
 * <p>约束方向按包的规则执行：宽度自上而下、高度自下而上；依赖方向未定时按
 * {@code auto} 处理，不等待。跨作用域的 seam 盒由所属作用域自己排，本引擎
 * 不测量回传。
 *
 * <p>本接口不做绘制、不改节点数据、不触发内容重载；盒子几何是唯一输出。
 */
public interface LayoutEngine {

    /**
     * 排布以 {@code root} 为根的盒子树。
     *
     * <p>调用方必须已经给 root 一个 definite 的 frame；本方法只读
     * {@link RenderBox#values()} 与中间数据，写各盒子的 frame / window / canvas。
     * 仅排布帧可调用，目标须属于独占候选树。渲染线程可同时读取另一版本。
     *
     * @param root   根盒子，不为 null，且必须是容器（实现 ChildBoxes）
     * @param bounds 根可用区域，宽高非负
     * @throws IllegalArgumentException 区域宽或高为负数
     */
    void layout(RenderBox root, RenderArea bounds);
}

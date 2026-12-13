package org.blackhuhu.commandsystem.api.sub_system.html.layout;

import org.blackhuhu.commandsystem.api.sub_system.html.register.RegisterLayout;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderBox;

/**
 * LayoutStep —— 注册的排布方法：排布流水线里的一步。
 *
 * <p>字段名、所属阶段与同阶段顺序由 {@link RegisterLayout} 声明，本接口只负责
 * 执行。步骤只读盒子的 {@link RenderBox#values()}（原始字符串）与计划里的中间
 * 数据，写中间数据或盒子几何；不碰节点、Root、渲染与事件。
 *
 * <p>实现必须无状态——同一实例被所有盒子复用，状态只能放在
 * {@link LayoutPlan#scratch()} 里。
 */
public interface LayoutStep {

    /**
     * 执行一步。
     *
     * <p>首次执行返回 true 表示本步骤需要子尺寸：驱动器挂起本节点、先排子；
     * 子弹栈后驱动器再次调用本方法，步骤通过 {@link LayoutPlan#pending()} 或
     * {@link LayoutPlan#scratch()} 判断这是恢复，继续完成。
     *
     * <p>{@code auto} 的处理遵循约束规则：依赖方向未定（indefinite）时按 auto，
     * 不得等待一个永远不会被确定的值。
     *
     * @param box  本步骤所属盒子，不为 null
     * @param plan 本节点本次布局的计划与中间数据，不为 null
     * @return true = 需要子尺寸，挂起等子；false = 本步骤完成
     */
    boolean apply(RenderBox box, LayoutPlan plan);
}

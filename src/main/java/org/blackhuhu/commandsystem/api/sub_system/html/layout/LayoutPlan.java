package org.blackhuhu.commandsystem.api.sub_system.html.layout;

import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderBox;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * LayoutPlan —— 一个盒子的排布计划：编译后的步骤序列 + 本次布局的中间数据。
 *
 * <p>步骤序列由注册表按盒子的排布键集合编译，可缓存复用；中间数据（可用空间、
 * 待回填键、测量结果、行游标）随每次布局重建，跑完即丢，不落进盒子。
 *
 * <p>盒子只保存最终几何与 {@link RenderBox#values()}；本接口是布局期间的临时
 * 工作区，所有“垃圾数据”都放这里，不进入节点、盒子或渲染数据。
 */
public interface LayoutPlan {

    /** 所属盒子，不为 null。 */
    RenderBox box();

    /** 编译后的步骤序列，只读、有序、无 null；布局期间不变。 */
    List<LayoutStep> steps();

    /** 当前步骤下标，从 0 开始；由驱动器推进，步骤不得修改。 */
    int cursor();

    /** 推进到下一步；已经结束时无操作。 */
    void advance();

    /** 步骤是否全部执行完。 */
    boolean done();

    /**
     * 待回填键：需要子尺寸才能确定的属性（如 {@code "height"}）。
     *
     * <p>步骤在挂起前把键加进来，恢复时读取并移除；驱动器据此判断挂起与恢复。
     * 返回可修改的只读视图，元素非 null。
     */
    Set<String> pending();

    /**
     * 本次布局的中间数据：键 → 值，布局期间可写，跑完丢弃。
     *
     * <p>用于可用空间、测量结果、行游标等临时数据；不得把渲染数据或跨帧状态
     * 放进这里。返回可修改的只读视图，键与值均不含 null。
     */
    Map<String, Object> scratch();
}

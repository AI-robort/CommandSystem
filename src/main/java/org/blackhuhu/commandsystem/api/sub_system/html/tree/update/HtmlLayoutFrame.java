package org.blackhuhu.commandsystem.api.sub_system.html.tree.update;

import org.blackhuhu.commandsystem.api.sub_system.html.layout.LayoutEngine;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderRoot;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderTreeBuffer;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;

/**
 * 整页排布帧。首次装载和排布输入失效时由 {@link HtmlUpdateFrame#complete()} 交出。
 * 只操作该更新帧移交的候选树，不能读取新的业务值、重跑 CSS 匹配或改写已发布树。
 * 整页遍历只决定计算范围。几何结果与基准相同的盒子必须复用原有几何快照，
 * 仅变化的外框、窗口或画布触发写时复制。排布不得更换逻辑身份或 LuaRef。
 * 单个盒子的计划挂起和恢复由布局引擎内部的
 * {@link org.blackhuhu.commandsystem.api.sub_system.html.layout.LayoutFrame} 表达。
 */
public interface HtmlLayoutFrame {
    /** 与更新帧相同的构建凭证。 */
    RenderTreeBuffer.Pending pending();

    /** 本次独占的候选入口，包含已完成的结构、样式与内容测量结果。 */
    RenderRoot.Draft root();

    /** 与更新帧使用同一份视口约束，不在遍历中改用新窗口尺寸。 */
    RenderArea bounds();

    /** 只在排布阶段使用的布局服务。 */
    LayoutEngine layoutEngine();

    /**
     * 全部作用域排布成功、绘制输入与命中区域一致后封存候选，进入 READY_TO_PUBLISH。
     * 交还后不得再写候选，实际切换由 {@link RenderTreeBuffer#publishReady()} 完成。
     * @throws IllegalStateException 排布未完成、重复交还或本批失效
     */
    void complete();
}

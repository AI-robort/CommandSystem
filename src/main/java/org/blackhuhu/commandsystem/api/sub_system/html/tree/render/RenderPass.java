package org.blackhuhu.commandsystem.api.sub_system.html.tree.render;

import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;

/**
 * 旧 CSS 属性工厂的兼容渲染快照，保留其原有字段、方法与调用约定。
 * 新 RenderNode / RenderSlot 不保存本类型；以下数据封闭协议只描述旧兼容链路。
 *
 * <ul>
 *   <li>{@code key}：<b>职责位</b>——同一节点内一个键只有一个槽，来源链按固定顺序
 *       决定谁提供值（实例标记 &gt; 组件默认 &gt; css）；一个槽按状态组合可有多份快照，
 *       但同一状态组合只保留一份；</li>
 *   <li>{@code priority}：<b>槽在节点槽表里的位置</b>（由键的注册渲染顺序给出，
 *       数值小 = 先执行 = 画在下层）。同一个键的所有状态快照共用同一个值——背景色
 *       无论在不在 hover 态都是背景色，不会因为状态变化排到别的槽后面；</li>
 *   <li>{@code render}：{@link CustomRender 唯一绘制函数形态}，构建时已把本键解析后的
 *       数据封闭进闭包。</li>
 * </ul>
 *
 * <p><b>数据封闭</b>：绘制期只接收渲染帧数据与渲染区域，没有参数包；
 * 因此本快照无法读取其他槽或其他节点的数据。
 *
 * <p><b>刷新</b>：值变或形状变都在提交点重建本 record，绘制期间不替换。
 * 几何不进闭包，重排与滚动都不触发重建。
 */
public record RenderPass(String key, int priority, CustomRender render) {

    /**
     * 执行绘制（渲染循环入口）：入参是帧与区域，帧在内部解包。
     *
     * <p>把 {@link RenderFrame#graphics()}、{@link RenderFrame#mouseX()}、
     * {@link RenderFrame#mouseY()} 与 {@link RenderFrame#partialTick()} 解出来，
     * 连同区域交给 {@link CustomRender#render}。渲染区域显式传递，几何不进闭包，
     * 重排换区域零重建；绘制只在该区域及调用前已有裁剪范围内进行。
     *
     * @param frame 本次绘制帧，不为 null
     * @param area  已排布的区域，不为 null，宽高不得为负数
     */
    public void draw(RenderFrame frame, RenderArea area) {
        render.render(frame.graphics(), frame.mouseX(), frame.mouseY(), frame.partialTick(), area);
    }

    /**
     * 测量：给定宽度返回本 pass 需要的最小高度——委托 {@link CustomRender#minHeight}
     * （绘制函数自报；不自报返回 0）。
     *
     * @param width 渲染宽度（换行 / 收缩的计算基准）
     * @return 该宽度下需要的最小高度（0 = 不自报）
     */
    public int minHeight(int width) {
        return render.minHeight(width);
    }

    /**
     * 测量：给定高度返回本 pass 需要的最小宽度——委托 {@link CustomRender#minWidth}
     * （绘制函数自报；不自报返回 0）。
     *
     * @param height 渲染高度（换行 / 收缩的计算基准）
     * @return 该高度下需要的最小宽度（0 = 不自报）
     */
    public int minWidth(int height) {
        return render.minWidth(height);
    }
}

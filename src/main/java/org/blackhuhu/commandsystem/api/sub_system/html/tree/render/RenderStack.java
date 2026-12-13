package org.blackhuhu.commandsystem.api.sub_system.html.tree.render;

import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderBox;

/**
 * RenderStack —— 渲染期的坐标栈：保存每个盒子的画布原点在屏幕上的位置。
 *
 * <p>盒子只保存相对父画布的位置（{@code frame} / {@code window} / {@code canvas}），
 * 渲染时把父画布原点逐级传下来：
 * <ul>
 *   <li>盒子的屏幕矩形 = 栈顶原点 + {@code frame()}；</li>
 *   <li>子级画布原点 = 栈顶原点 + {@code window()} 左上 + {@code canvas()} 偏移；</li>
 *   <li>滚动只改 {@code canvas()}，下一帧栈自然算出新位置，不需要重排。</li>
 * </ul>
 *
 * <p><b>视口裁剪</b>：初始裁剪区是屏幕窗口；每压入一个盒子，裁剪区取父裁剪区与
 * 该盒子 {@code window()} 屏幕矩形的交集。盒子与裁剪区不相交时整棵子树跳过——
 * 这是安全的，因为绘制对 frame 硬裁剪。裁剪只作用于渲染；布局、命中与事件仍
 * 使用完整树。
 *
 * <p>栈不持有盒子数据、不触发布局或绘制；压入/弹出是纯坐标运算。
 */
public interface RenderStack {

    /** 重置栈并设置初始裁剪区（屏幕坐标系），清空已有帧。 */
    void reset(RenderArea screen);

    /**
     * 压入一个盒子。
     *
     * @param box     盒子，不为 null
     * @param originX 该盒子所在画布原点的屏幕 x
     * @param originY 该盒子所在画布原点的屏幕 y
     */
    void push(RenderBox box, int originX, int originY);

    /** 弹出栈顶；空栈时无操作。 */
    void pop();

    /** 栈顶盒子；空栈返回 null。 */
    RenderBox box();

    /** 栈顶画布原点的屏幕 x；空栈返回 0。 */
    int originX();

    /** 栈顶画布原点的屏幕 y；空栈返回 0。 */
    int originY();

    /** 栈顶盒子 frame 的屏幕矩形；空栈或尚未排布时返回 null。 */
    RenderArea frame();

    /** 栈顶盒子 window 的屏幕矩形；空栈、非容器或尚未排布时返回 null。 */
    RenderArea window();

    /**
     * 子级画布原点的屏幕 x：栈顶原点 + window 左上 + canvas 偏移。
     * 空栈或非容器时返回 0。
     */
    int childOriginX();

    /** 子级画布原点的屏幕 y；语义同 {@link #childOriginX()}。 */
    int childOriginY();

    /** 当前裁剪区（屏幕坐标，已按各级 window 收窄）；空栈返回 reset 时的屏幕区域。 */
    RenderArea clip();

    /** 栈顶盒子的 frame 是否与当前裁剪区相交；空栈或尚未排布返回 false。 */
    boolean visible();
}

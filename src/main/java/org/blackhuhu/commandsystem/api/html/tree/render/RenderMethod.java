package org.blackhuhu.commandsystem.api.html.tree.render;

import net.minecraft.client.gui.GuiGraphics;
import org.blackhuhu.commandsystem.api.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.html.tree.data.ValueSource;

/**
 * 跨节点复用的无状态绘制方法；不捕获某个节点的当前业务值。
 *
 * <p>更新帧使用测量方法完成内容尺寸和布局；渲染帧只传已算好的屏幕区域与读取口，
 * 由本方法自行取值。不得保存画笔、帧或节点读取口供后续节点使用，不回写几何或业务状态。
 */
@FunctionalInterface
public interface RenderMethod {

    /** 更新阶段测量最小高度；0 表示不自报。不得在绘制中补测或回写盒子。 */
    default int minHeight(int width, ValueSource source) {
        return 0;
    }

    /** 更新阶段测量最小宽度；0 表示不自报。读取须遵守来源所属线程。 */
    default int minWidth(int height, ValueSource source) {
        return 0;
    }

    /**
     * 在调用区间内自行读取 source 并绘制；source 是读取口本身，不是预取后的值。
     * 区域与鼠标使用同一 GUI 缩放坐标系，裁剪和绘制状态恢复由 RenderFrame 保证。
     *
     * @param graphics 本次 GUI 入口，不为 null，不接管其寿命
     * @param mouseX 鼠标横坐标
     * @param mouseY 鼠标纵坐标
     * @param partialTick 帧插值
     * @param area 更新完成后经坐标栈换算的屏幕区域，不为 null
     * @param source 当前项的数据读取口，不为 null；允许其值为 null
     */
    void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick,
                RenderArea area, ValueSource source);

    /** 接收本盒与祖先窗口相交后的实际可见区；默认沿用原绘制入口，不改变其 area 语义。 */
    default void renderClipped(GuiGraphics graphics, int mouseX, int mouseY, float partialTick,
                               RenderArea area, RenderArea clip, ValueSource source) {
        render(graphics, mouseX, mouseY, partialTick, area, source);
    }
}

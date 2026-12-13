package org.blackhuhu.commandsystem.api.sub_system.html.tree.render;

import net.minecraft.client.gui.GuiGraphics;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;

/**
 * 旧 CSS 属性工厂的兼容绘制函数，原有方法与执行约定不变。
 * 新节点链路使用 RenderMethod 与 ValueSource，不由组件为每个值生成本类型。
 *
 * <p><b>数据在构建时封闭</b>：工厂在构建快照时把该键解析后的数据捕获进闭包。
 * 工厂是可信代码，可以读取本节点的多个槽来合成一份快照；执行期只接收画笔、
 * 鼠标位置、帧插值与渲染区域，不接收参数包。因此一个 CustomRender 只能画
 * 它自己那份封闭数据，绘制期没有读取其他槽、其他节点数据的通道。
 *
 * <p><b>几何显式传入</b>：区域不进闭包，重排、滚动都以新区域重绘，不需要重建函数。
 * 绘制只能画在传入的 {@link RenderArea} 内（越出裁剪）；画笔每帧新实例，不作闭包捕获。
 */
public interface CustomRender {

    /**
     * 执行渲染；闭包内已烘本槽的解析结果，只按帧数据与区域绘制。
     *
     * @param graphics    本帧画笔（每帧新实例——直用不存）
     * @param mouseX      鼠标 x 坐标（与渲染区域使用相同的缩放坐标系）
     * @param mouseY      鼠标 y 坐标（与渲染区域使用相同的缩放坐标系）
     * @param partialTick 帧插值
     * @param area        渲染区域（画布矩形——绘制在此内进行，越出裁剪）
     */
    void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick, RenderArea area);

    /**
     * 测量：给定宽度返回本绘制需要的<b>最小高度</b>——绘制函数知道自己画什么、要多高。
     * 不自报的绘制返回 0，高度由分配决定。
     *
     * @param width 渲染宽度（换行 / 收缩的计算基准）
     * @return 该宽度下需要的最小高度（0 = 不自报）
     */
    int minHeight(int width);

    /**
     * 测量：给定高度返回本绘制需要的<b>最小宽度</b>——与 {@link #minHeight(int)} 对称。
     * 不自报的绘制返回 0，宽度由分配决定。
     *
     * @param height 渲染高度（换行 / 收缩的计算基准）
     * @return 该高度下需要的最小宽度（0 = 不自报）
     */
    int minWidth(int height);
}

package org.blackhuhu.commandsystem.api.sub_system.html.tree.render;

import net.minecraft.client.gui.GuiGraphics;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.data.ValueSource;

/**
 * 同一客户端注册表内，每个胜出绘制键只保留一个无状态方法实例，跨页面和节点复用。
 * 同一实例可能同时测量候选节点并绘制当前节点，不得缓存本次参数或共享可写的测量中间状态。
 * 依赖客户端线程的资源须由宿主预先准备，测量过程不能直接访问游戏线程专属对象。
 *
 * <p>更新帧调用测量方法，排布帧计算几何。绘制时只传已确定的屏幕区域与值快照，
 * 由本方法自行取值。不得保存画笔、帧或节点读取口供后续节点使用，不回写几何或业务状态。
 */
@FunctionalInterface
public interface RenderMethod {

    /** 更新阶段测量最小高度；0 表示不自报。不得在绘制中补测或回写盒子。 */
    default int minHeight(int width, ValueSource.Snapshot source) {
        return 0;
    }

    /** 更新阶段测量最小宽度；0 表示不自报。读取须遵守来源所属线程。 */
    default int minWidth(int height, ValueSource.Snapshot source) {
        return 0;
    }

    /**
     * 在调用区间内按需读取本帧冻结的 source 并绘制，不重新求值。
     * 区域与鼠标使用同一 GUI 缩放坐标系，裁剪和绘制状态恢复由 RenderFrame 保证。
     *
     * @param graphics 本次 GUI 入口，不为 null，不接管其寿命
     * @param mouseX 鼠标横坐标
     * @param mouseY 鼠标纵坐标
     * @param partialTick 帧插值
     * @param area 更新完成后经坐标栈换算的屏幕区域，不为 null
     * @param source 当前项的值快照，不为 null；允许其值为 null
     */
    void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick,
                RenderArea area, ValueSource.Snapshot source);

    /** 接收本盒与祖先窗口相交后的实际可见区；默认沿用原绘制入口，不改变其 area 语义。 */
    default void renderClipped(GuiGraphics graphics, int mouseX, int mouseY, float partialTick,
                               RenderArea area, RenderArea clip, ValueSource.Snapshot source) {
        render(graphics, mouseX, mouseY, partialTick, area, source);
    }
}

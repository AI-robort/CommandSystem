package org.blackhuhu.commandsystem.api.html.tree.render;

import net.minecraft.client.gui.GuiGraphics;
import org.blackhuhu.commandsystem.api.html.tree.NodeState;
import org.blackhuhu.commandsystem.api.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.html.tree.data.ValueSource;

import java.util.Objects;
import java.util.Set;

/**
 * 一次绘制的画笔、输入与坐标上下文。
 * 不收集脏数据，不求值监听、不测量、不布局，也不采纳来源版本。
 * 本帧不得存进模板、节点、数据读取口或共享渲染方法供后续帧使用。
 */
public interface RenderFrame {

    /** GUI 入口提供的画笔，不为 null，不接管其生命周期。 */
    GuiGraphics graphics();

    /** 鼠标横坐标，与绘制区域使用同一 GUI 缩放坐标系。 */
    int mouseX();

    /** 鼠标纵坐标，与绘制区域使用同一 GUI 缩放坐标系。 */
    int mouseY();

    /** 本次 GUI 入口提供的帧插值。 */
    float partialTick();

    /** 坐标与裁剪栈，不为 null；遍历开始时 reset，压栈与弹栈必须成对。 */
    RenderStack stack();

    /**
     * 同步调用共享渲染方法，把读取口本身传入，不先调用 source.value()。
     *
     * <p>area 已由更新布局及坐标栈算出，宽高非负；零尺寸不绘制。
     * 实现必须将裁剪限制为 area 与现有裁剪的交集，并在正常返回或异常时恢复
     * 调用前的裁剪及本次修改的画笔状态。不得在此补布局、延后调用或保存节点数据。
     */
    void draw(RenderMethod method, RenderArea area, ValueSource source);

    /**
     * 按当前节点状态调度一个渲染值项。条件不满足或区域为空时，不取值、不创建执行器。
     * 该项被跳过不表示跳过其他键或子节点；遍历方负责继续处理它们。
     *
     * @throws NullPointerException 任一参数为 null
     * @throws IllegalArgumentException 区域宽或高为负数
     */
    default void draw(RenderSlot slot, Set<NodeState> states, RenderArea area) {
        Objects.requireNonNull(slot, "slot");
        Objects.requireNonNull(states, "states");
        Objects.requireNonNull(area, "area");
        if (area.w() < 0 || area.h() < 0) {
            throw new IllegalArgumentException("绘制区域宽高不得为负数");
        }
        if (area.w() == 0 || area.h() == 0 || !slot.condition().matches(states)) {
            return;
        }
        draw(slot.method(), area, slot.source());
    }
}

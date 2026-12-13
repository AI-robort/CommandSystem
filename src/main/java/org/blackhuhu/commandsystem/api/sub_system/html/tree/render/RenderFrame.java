package org.blackhuhu.commandsystem.api.sub_system.html.tree.render;

import net.minecraft.client.gui.GuiGraphics;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.NodeState;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderTreeBuffer;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.data.ValueSource;

import java.util.Set;

/**
 * 一次绘制的画笔、输入与坐标上下文，不是更新帧或 Lua 执行帧。
 * 不收集脏数据，不求值监听、不测量、不布局，也不采纳来源版本。
 * 本帧不得存进模板、节点、数据读取口或共享渲染方法供后续帧使用。
 */
public interface RenderFrame {
    /**
     * 每次绘制开始时由页面取得的唯一视图，即使首次加载尚无可用树，也要创建渲染帧。
     * 全部子作用域借用同一份视图，遍历中不能再次取树。页面宿主在绘制结束后负责归还。
     */
    RenderTreeBuffer.View view();

    /**
     * 首次加载尚无当前树时，按本帧视图显示加载阶段、进度条或首屏失败信息。
     * 未知总量显示不定进度。此入口不等待后台结果，也不依赖候选页面自身的绘制槽。
     */
    void drawLoading();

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
     * 同步调用共享渲染方法，传入已发布快照，不先调用 source.value()。
     *
     * <p>area 已由更新布局及坐标栈算出，宽高非负；零尺寸不绘制。
     * 实现必须将裁剪限制为 area 与现有裁剪的交集，并在正常返回或异常时恢复
     * 调用前的裁剪及本次修改的画笔状态。不得在此补布局、延后调用或保存节点数据。
     */
    void draw(RenderMethod method, RenderArea area, ValueSource.Snapshot source);

    /**
     * 按本版节点状态调度。命中后使用 slot.method() 和 slot.source()，不查注册表。
     * 条件不满足或区域为空时跳过，不读取该项的值。
     * 该项被跳过不表示跳过其他键或子节点；遍历方负责继续处理它们。
     *
     * @throws NullPointerException 任一参数为 null
     * @throws IllegalArgumentException 区域宽或高为负数
     * @throws IllegalStateException 传入其他版本的绘制项或已归还视图
     */
    void draw(RenderSlot slot, Set<NodeState> states, RenderArea area);
}

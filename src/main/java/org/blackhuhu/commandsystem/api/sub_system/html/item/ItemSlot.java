package org.blackhuhu.commandsystem.api.sub_system.html.item;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.item.ItemStack;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.sub_system.html.item.cache.ItemCache;
import org.blackhuhu.commandsystem.api.sub_system.html.item.cache.ItemIndex;

import java.util.List;
import java.util.UUID;

/**
 * 可独立复用的单个物品展示格：原版物品底层与数量选择、附加绘制上层。
 *
 * <p>实例属于客户端 GUI 线程；读取、输入、更新、绘制和释放均在该线程串行执行。
 * 只持有调用方已取得的只读缓存句柄，不持有世界容器、LuaRef 或完整物品副本。
 * HTML 宿主后续适配时须转交输入意图，不能把本实例放进跨线程的 ValueSource.payload。
 * 本阶段不定义物品栏列表、HTML 标签或物品使用指令。
 *
 * <p>数量使用 long。绑定分为类型汇总和固定原始槽位；选择同时核对绑定身份及实际 Item 类型。
 * 绑定、模式、输入与叠加绘制的完整语义见本包契约。
 */
public interface ItemSlot extends AutoCloseable {

    /** 当前缓存标记；未绑定时为 null。两种标记都不使用汇总列表的排序下标作为身份。 */
    Binding binding();

    /** 当前交互模式，初始为 CLICK。 */
    Mode mode();

    /**
     * 当前有效的已提交选中数量；按当前缓存总量夹紧。
     * 当前物品类型变化、物品消失或缓存关闭时返回 0；读取不修改状态。
     */
    long selectedCount();

    /** 输入模式下尚待确认的文本；点击模式返回空字符串。 */
    String inputText();

    /** 附加绘制的只读有序列表；不含内置的数量与输入框绘制。 */
    List<Overlay> overlays();

    /**
     * 绑定调用方已获准读取的缓存及两种标记之一，不接管缓存寿命。
     * cache、binding 及标记中的字段不为 null，否则抛出 NullPointerException。
     * cacheId 须与 cache.id 一致；Item 类型和来源须是规范标识，原始槽号须非负，
     * 非法标记抛出 IllegalArgumentException，保留旧绑定。
     * 当前没有对应物品、来源未链接或原始槽号越界时暂画空格，保留标记以等待后续数据；
     * 不自动链接来源或创建新缓存。同一缓存对象、同一标记重复绑定不重置状态；
     * 换绑定清空选择与草稿，回到 CLICK。
     */
    void bind(ItemCache cache, Binding binding);

    /** 清空绑定、选择和草稿，回到 CLICK；不移除共享缓存，不清除附加绘制列表。 */
    void unbind();

    /**
     * 同步当前缓存身份与数量约束；宿主在输入处理及每轮绘制前的更新阶段调用。
     * 当前 Item 类型变化或当前项不可用时清空选择、取消编辑并回到 CLICK，保留绑定标记；数量减少时
     * 夹紧已提交数量，之后数量恢复不会自动恢复被夹掉的选择。不会改布局或发网络请求。
     */
    void update();

    /**
     * 切换交互模式；不为 null，同模式重复设置不重置草稿。
     * 进入 INPUT 时用当前选中数量初始化草稿；无当前物品时保持 CLICK。
     * 切回 CLICK 丢弃未确认草稿，保留已提交数量。
     */
    void setMode(Mode mode);

    /**
     * 设置选中总量并按当前可用总数夹紧；负数抛出 IllegalArgumentException。
     * 无当前物品时结果为 0；INPUT 模式同时将草稿同步为实际选中量。
     */
    void setSelectedCount(long count);

    /**
     * 宿主完成命中测试后调用。CLICK 模式且有物品时，0 为左键加一，1 为右键减一，
     * 限制在 0..当前总数内，不发生 long 溢出；识别这两种点击返回 true，即使已到边界。
     * 其他按键、空格或 INPUT 模式返回 false，不修改数量。
     */
    boolean click(int button);

    /**
     * 替换输入草稿，不修改已提交数量；仅 INPUT 模式可用，否则抛出 IllegalStateException。
     * text 不为 null，允许空串或最多 19 个 ASCII 十进制数字；其他文本抛出
     * IllegalArgumentException 并保留原草稿。文本是否超出 long 范围在确认时判断。
     */
    void setInputText(String text);

    /**
     * INPUT 模式确认草稿为选中总量，按确认时的缓存数量夹紧；成功返回 true，
     * 草稿规范化为实际选中量并保留 INPUT 模式。
     * 空串、long 溢出、当前物品已换组/消失或非 INPUT 模式返回 false；
     * 不把旧物品的草稿提交给新物品。对应宿主的 Enter 操作。
     */
    boolean confirmInput();

    /**
     * 替换附加绘制列表，防御复制，不接受 null 列表或元素；按传入顺序执行。
     * 扩展自行管理纹理等资源，单格不接管扩展资源的释放。
     */
    void setOverlays(List<Overlay> overlays);

    /**
     * 在客户端 GUI 线程绘制；graphics、area、clip 均不为 null，不接管画笔寿命。
     * 每次读取绑定缓存的最新 Snapshot 一次，再按标记查询正向或反向索引；底层和所有上层复用
     * 该次解析结果，不保存旧 Snapshot / ItemStack 供下一帧使用。
     *
     * <p>先绘制卡底、中央物品图标或卡面 PNG、右下总量及宿主配置的左下状态，再执行 Overlay。
     * 上栏在点击模式显示左上选中数量及宿主配置的右侧数值，在输入模式显示草稿及悬停时的加减按钮。
     * 空格保留卡底。选中边框由 HTML 宿主按自身 CSS 绘制。
     * 本方法只读；若 update 后缓存又变动，也须即时屏蔽旧物品选择，不能在绘制中回写状态。
     *
     * <p>使用宿主给定的固定几何；不执行布局、Lua、世界查询或网络请求。
     * 只在 area 与 clip 的交集中绘制，恢复本次修改的绘制状态；零尺寸区域不绘制。
     */
    void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick,
                RenderArea area, RenderArea clip);

    /**
     * 幂等释放本格的绑定和交互状态，解除附加绘制引用，不关闭共享缓存。
     * close 之后其他方法抛出 IllegalStateException。
     */
    @Override
    void close();

    /** 两种互斥的只读来源标记，不包含 ItemStack 或 NBT；合法性由 bind 校验。 */
    sealed interface Binding permits GroupBinding, SourceSlotBinding {
        UUID cacheId();
    }

    /** 按 Item 注册名查询反向汇总；组在列表中重排不改变绑定的物品类型。 */
    record GroupBinding(UUID cacheId, String itemId) implements Binding { }

    /** 按来源及原始槽号查询正向表；槽内换物品后保持地址，显示该位置的新物品。 */
    record SourceSlotBinding(UUID cacheId, ItemIndex.Address address) implements Binding { }

    enum Mode { CLICK, INPUT }

    /** 两种标记解析后的共同绘制内容；数量分别取汇总总量或单个原始槽的数量。 */
    interface Content {
        String itemId();
        long count();
        /** 客户端 GUI 线程取得独立副本，不暴露缓存内部的可变 ItemStack。 */
        ItemStack copyStack();
    }

    /**
     * 单次绘制解析后的只读上下文；binding 未绑定时为 null，item 不可用时为 null。
     * item 来自本帧固定的缓存快照，可读取对应类型、数量和物品的独立副本。
     * selectedCount 已核对组键并按本帧总量夹紧；inputText 在有效 INPUT 模式保留草稿，其他情况为空。
     * 不得保留此上下文供后续帧或其他格子使用。
     */
    record OverlayContext(Binding binding, Content item, Mode mode,
                          long selectedCount, String inputText) { }

    /**
     * 单格上层扩展口，可附加图片、角标等。空格也调用，由 context.item 判定内容是否存在。
     * 在客户端 GUI 线程执行，使用与宿主相同的 GUI 坐标；area 为本格实际绘制区域，
     * 裁剪已生效。只能绘制，不得重入修改格子、缓存或布局，不保存画笔。
     */
    @FunctionalInterface
    interface Overlay {
        void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick,
                    RenderArea area, OverlayContext context);
    }
}

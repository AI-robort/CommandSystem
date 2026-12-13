package org.blackhuhu.commandsystem.api.sub_system.html.item;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * 卡槽四角与中央状态列表的注册契约。所有操作在客户端 GUI 线程执行。
 * 使用 {@link RegisterItemSlotOverlays} 声明自动注册入口。
 */
public interface ItemSlotOverlayRegistry {
    ResourceLocation DEFAULT_CARD_TYPE = ResourceLocation.fromNamespaceAndPath("command_system", "default");
    /** 物品栏未指定模板时使用的内置渲染模板。 */
    ResourceLocation DEFAULT_TEMPLATE = ResourceLocation.fromNamespaceAndPath("command_system", "default_card_slot");

    enum Position { TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

    /**
     * 用当前格子的代表物品匹配卡种，按优先级降序、完整卡种 ID 升序选首个匹配项。
     * 空格及没有命中时返回默认卡种。宿主每次绘制只解析一次卡种，供四角与中央列表共用。
     */
    ResourceLocation cardType(ItemSlot.OverlayContext context);

    /**
     * 执行该卡种在此角登记的读取器。仅在此角未登记读取器时使用默认卡种的读取器。
     * 每个读取器最多贡献一个值，返回空时略去该项。空格返回空列表。
     * 返回不可变列表，左下按登记顺序排列，其余角最多一项。
     */
    <T> List<T> read(ResourceLocation cardType, Corner<T> corner, ItemSlot.OverlayContext context);

    /**
     * 按登记顺序读取中央状态，返回不可变列表。仅在该卡种未登记中央读取器时使用默认卡种的读取器。
     * 每个读取器最多贡献一个单元，返回空时略去该项。空格返回空列表。
     * 卡槽从物品图标区域的左上角逐行显示图标、名称和数值，超出可视范围的条目通过右侧滑块浏览。
     */
    List<StatusEntry> readCenterAttributes(ResourceLocation cardType, ItemSlot.OverlayContext context);

    /**
     * 按物品栏选择的模板查找此角的渲染器。每个模板先查指定卡种，再查默认卡种。
     * 指定模板缺少可用渲染器时，再按相同顺序查默认模板。查找渲染器不会调用数据读取器。
     */
    <T> Optional<CornerRenderer<T>> renderer(ResourceLocation templateId, ResourceLocation cardType, Corner<T> corner);

    /**
     * 登记一个卡种，用代表物品的 Item ID 或组件匹配。默认卡种已存在，无需登记。
     *
     * @throws IllegalArgumentException 卡种 ID 已登记或为默认卡种 ID
     */
    void registerCardType(ResourceLocation id, int priority, Predicate<ItemSlot.OverlayContext> matches);

    /**
     * 为已登记的卡种和角登记读取器。左下支持多个读取器，其余每角只支持一个。
     * 读取器 ID 在同一卡种的同一角内唯一。登记读取器不影响渲染器。
     *
     * @throws IllegalArgumentException 卡种未登记、读取器 ID 重复或该角已达到读取器数量上限
     */
    <T> void registerReader(ResourceLocation cardType, Corner<T> corner,
                            ResourceLocation readerId, DataReader<T> reader);

    /**
     * 为已登记的卡种登记中央状态读取器。同一卡种可登记多个读取器，数值为 0 的单元照常展示。
     *
     * @throws IllegalArgumentException 卡种未登记或读取器 ID 在该卡种的中央列表内重复
     */
    void registerCenterAttribute(ResourceLocation cardType, ResourceLocation readerId, DataReader<StatusEntry> reader);

    /**
     * 为指定模板中的卡种和角登记一个渲染器。模板首次登记渲染器时建立。
     * 同一卡种的四角数据读取器由各模板共用。
     *
     * @throws IllegalArgumentException 卡种未登记，或同一模板的同一卡种和角已有渲染器
     */
    <T> void registerRenderer(ResourceLocation templateId, ResourceLocation cardType, Corner<T> corner,
                              CornerRenderer<T> renderer);

    /** 四个位置各有一份固定的数据契约，读取器和渲染器通过同一个类型化常量登记。 */
    final class Corner<T> {
        public static final Corner<Selection> TOP_LEFT = new Corner<>(Position.TOP_LEFT, Selection.class);
        public static final Corner<Meter> TOP_RIGHT = new Corner<>(Position.TOP_RIGHT, Meter.class);
        public static final Corner<StatusEntry> BOTTOM_LEFT = new Corner<>(Position.BOTTOM_LEFT, StatusEntry.class);
        public static final Corner<Long> BOTTOM_RIGHT = new Corner<>(Position.BOTTOM_RIGHT, Long.class);

        private final Position position;
        private final Class<T> dataType;

        private Corner(Position position, Class<T> dataType) {
            this.position = position;
            this.dataType = dataType;
        }

        public Position position() { return position; }

        public Class<T> dataType() { return dataType; }
    }

    @FunctionalInterface
    interface DataReader<T> {
        /** 读取本帧的代表物品、总数、选中数或输入状态。只访问本地快照，返回空表示本读取器无数据。 */
        Optional<T> read(ItemSlot.OverlayContext context);
    }

    @FunctionalInterface
    interface CornerRenderer<T> {
        /** 在宿主分配的区域内绘制本帧已读数据。渲染器只绘制，不保留画笔或重新取数。 */
        void render(DrawContext context, List<T> values);
    }

    /** 本角可使用的 GUI 区域，以及与该区域使用相同坐标系的鼠标位置。 */
    record DrawContext(GuiGraphics graphics, RenderArea area, int mouseX, int mouseY, float partialTick) { }

    /** 左上角数据。数量编辑模式下由宿主为左上角分配整个上栏。 */
    record Selection(long count, ItemSlot.Mode mode, String inputText) { }

    /** 右上角数据。当前值与最大值使用相同单位，例如生命点数或剩余耐久。 */
    record Meter(double current, double maximum) { }

    /**
     * 左下角或中央列表的一个读取器贡献的状态单元及其补充详情。详情可以为空列表。
     * 同一张牌的各读取器使用相同的 subjectId，例如绑定实体的 UUID。状态更新时沿用该 ID，
     * 让宿主在汇总当前单元及全部详情后保留同一张牌的滚动位置。
     */
    record StatusEntry(String subjectId, IconCount unit, List<Component> details) {
        public StatusEntry {
            Objects.requireNonNull(subjectId, "subjectId");
            Objects.requireNonNull(unit, "unit");
            details = List.copyOf(details);
        }
    }

    /**
     * 状态单元。sprite 是 textures/gui/sprites 下的图集 ID，不带目录前缀或 .png。
     * 左下角在悬停提示中显示说明，中央列表直接在行内显示说明与数值。
     */
    record IconCount(ResourceLocation sprite, long count, Component label) {
        public IconCount {
            Objects.requireNonNull(sprite, "sprite");
            Objects.requireNonNull(label, "label");
        }

        public IconCount(ResourceLocation sprite, long count) {
            this(sprite, count, Component.empty());
        }
    }

    /** 附加的逐行详情。subjectId 是当前牌或所代表实体的稳定标识，用于保留同一对象的滚动位置。 */
    record Tooltip(String subjectId, List<Component> lines) {
        public Tooltip {
            Objects.requireNonNull(subjectId, "subjectId");
            lines = List.copyOf(lines);
        }
    }

    /**
     * 左下角汇总给提示框的快照。提示框先逐行显示各单元，再显示可选详情。
     * 单元为空时不显示角标或提示框。发布后不得修改其中的文字组件。
     */
    record SlotStatus(List<IconCount> units, Optional<Tooltip> tooltip) {
        public SlotStatus {
            units = List.copyOf(units);
            Objects.requireNonNull(tooltip, "tooltip");
        }
    }
}

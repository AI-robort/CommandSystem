package org.blackhuhu.commandsystem.api.sub_system.html.selector;

import java.util.List;
import java.util.Objects;

/**
 * screen_selector 的世界查询端口，仅由 Minecraft 客户端线程调用。
 *
 * <p>组件及 Lua 线程不直接调用本端口；宿主通过非阻塞命令／不可变结果交接。
 * 端口不拥有组件、LuaRef 或 LuaTable，不向结果放入 Entity、Level 等活对象。
 * Frame 由提供方在一次世界绘制后捕获，包含本次真实相机／投影，且仅在客户端线程使用。
 * GUI 坐标以整个游戏画面为基准，左上为原点，不把组件局部区域当作整个世界视口。
 */
public interface ScreenSelectorWorld {

    /**
     * 方块描边渲染器的全局登记键。组件通过宿主提供的
     * {@link org.blackhuhu.commandsystem.api.sub_system.html.file.component.ClientRenderData.Source} 提交当前目标。
     * 请求的必填字符串字段 {@code block} 使用
     * 按世界维度和方块坐标确定的实例 id，
     * 例如 {@code minecraft:overworld|12,64,-3}。选中另一个方块时替换该来源的请求，
     * 失去方块目标时撤回。渲染器用当前帧的世界和视锥计算边线，鼠标拖框由组件的 HTML 绘制层处理。
     * 可选字符串字段 {@code block-outline-color}、{@code target-outline-width} 沿用组件的 CSS 语义，
     * 缺省时使用描边渲染器的内置默认值。
     */
    String BLOCK_OUTLINE_RENDERER_ID = "command_system:selector_overlay";

    /** 捕获当前可择取的实际世界画面；无世界、无人机等待有效画面时返回 null。 */
    Frame capture(int guiWidth, int guiHeight, float partialTick);

    /** 同帧屏幕点的最近可选方块／实体；未命中返回 null，对应 Lua single=nil。 */
    SingleTarget pick(Frame frame, double guiX, double guiY);

    /** 在客户端主线程尝试对次键短按命中的方块发起交互。返回 true 表示已接管本次短按。 */
    default boolean useBlock(BlockTarget target) { return false; }

    /** 框选相交且未被方块遮挡的存活 LivingEntity；只读结果，不含重复 UUID 或方块。 */
    List<EntityTarget> box(Frame frame, Rect rectangle);

    /** 刷新原列表中的存活实体，移除死亡、卸载、维度不符或身份已变化的项；不因墙体再遮挡而增删。 */
    List<EntityTarget> retainLiving(Frame frame, List<EntityTarget> selected);

    /**
     * 以本次 Frame 投影单个方块的实际碰撞形状边线；空碰撞形状不画占位立方体。
     * 实体模型轮廓由 setEntityHighlights 交给世界渲染通道，不画实体包围盒。
     */
    List<Outline> outlines(Frame frame, SingleTarget single, EntitySelection entities);

    /**
     * 替换一个组件 owner 的客户端实体发光标记；仅 Minecraft 客户端线程调用。
     * targets 只含不可变身份信息，color 沿用 entity-outline-color 的 CSS 颜色格式。
     * 空列表表示立即撤销本 owner，不能清除其他 owner 或原版发光效果。
     * 实现须核验当前世界、维度、实体 ID/UUID/type 及存活性，不修改实体同步标志、药水或队伍。
     * 组件离开当前有效画面、禁用、关闭、换维度及世界端口替换时须配对撤销。
     * 默认无操作，允许不支持模型轮廓的宿主和测试端口沿用查询能力。
     */
    default void setEntityHighlights(String owner, List<EntityTarget> targets, String color) {}

    /**
     * 屏幕方向的持续平移；horizontal 向右为正，vertical 向下为正，向量长度不大于 1。
     * speed 为每秒方块数，elapsedSeconds 为非负有限时间。无人机未启用时不移动玩家。
     * 移动保持高度和旋转，必须沿既有无人机 moveTo 的范围与就绪约束。
     */
    void pan(double horizontal, double vertical, double speed, double elapsedSeconds);

    /**
     * 客户端相机旋转增量（度）；未启用无人机时无操作，俯角继续遵循无人机限制。
     * 新角度的画面未被就绪区块覆盖时保留原有效角度，后续输入仍可继续旋转。
     */
    default void rotate(double yawDelta, double pitchDelta) {}

    /**
     * 沿此画面中鼠标对应的世界射线移动相机，distance 为方块数，正数向前、负数后退。
     * 保持相机FOV，复用既有移动范围和加载就绪限制；不移动玩家实体。
     */
    default void dolly(Frame frame, double guiX, double guiY, double distance) {}

    /** 当前实际重绑定的前／后／左／右按键是否匹配；不得只硬编码 WASD。 */
    boolean isMovementKey(int keyCode, int scanCode);

    /** 取得或释放移动抑制；幂等，释放后不得残留“按住”状态或强制移动玩家。 */
    void captureMovement(boolean captured);

    /** 客户端帧令牌；不能经命令结果或 Lua 返回值把此令牌传到其他线程。 */
    interface Frame {
        long id();
        String dimension();
        int guiWidth();
        int guiHeight();
    }

    enum Kind { BLOCK, ENTITY }

    /** 所有结果值类型只保存不可变纯值；坐标为有限 double。 */
    record Point(double x, double y, double z) {
        public Point {
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
                throw new IllegalArgumentException("坐标必须有限");
            }
        }
    }

    /** GUI 逻辑像素矩形；反向拖拽应在创建此值前归一化。 */
    record Rect(double x, double y, double width, double height) {
        public Rect {
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(width)
                    || !Double.isFinite(height) || width < 0 || height < 0) {
                throw new IllegalArgumentException("选择矩形必须有限且宽高非负");
            }
        }
    }

    record BlockTarget(String dimension, int x, int y, int z, String face, Point hit) {
        public BlockTarget {
            Objects.requireNonNull(dimension, "dimension");
            Objects.requireNonNull(face, "face");
            Objects.requireNonNull(hit, "hit");
        }
    }

    /** uuid 为标准字符串，type 为实体注册名；不保存 Entity 句柄。 */
    record EntityTarget(String dimension, int id, String uuid, String type, Point position) {
        public EntityTarget {
            Objects.requireNonNull(dimension, "dimension");
            Objects.requireNonNull(uuid, "uuid");
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(position, "position");
        }
    }

    /** 第一份组件数据：当前鼠标选中的单个实体或方块；无目标用 null，不混入框选列表。 */
    record SingleTarget(Kind kind, BlockTarget block, EntityTarget entity) {
        public SingleTarget {
            Objects.requireNonNull(kind, "kind");
            if (kind == Kind.BLOCK && (block == null || entity != null)
                    || kind == Kind.ENTITY && (entity == null || block != null)) {
                throw new IllegalArgumentException("命中类型与目标不一致");
            }
        }
    }

    /**
     * 第二份组件数据：框选的存活实体，只由 box／retainLiving 的结果构建。
     * 与单个鼠标目标独立保存，点击地面不清空此列表。跨 Lua 的字段编码不在此定义。
     */
    record EntitySelection(long version, long frameId, String dimension, List<EntityTarget> entities) {
        public EntitySelection {
            Objects.requireNonNull(dimension, "dimension");
            entities = List.copyOf(entities);
        }

        public static EntitySelection empty() {
            return new EntitySelection(0, 0, "", List.of());
        }
    }

    /** 已投影到整屏 GUI 坐标的线段；提供方须裁去实际视体之外的部分。 */
    record Line(double x1, double y1, double x2, double y2) {
        public Line {
            if (!Double.isFinite(x1) || !Double.isFinite(y1) || !Double.isFinite(x2) || !Double.isFinite(y2)) {
                throw new IllegalArgumentException("轮廓坐标必须有限");
            }
        }
    }

    record Outline(Kind kind, boolean hovered, List<Line> lines) {
        public Outline {
            Objects.requireNonNull(kind, "kind");
            lines = List.copyOf(lines);
        }
    }

    /** 用于 ValueSource.payload 的不可变绘制负载，不含组件、Root、Lua 或世界对象。 */
    record Overlay(List<Outline> outlines, Rect rectangle) {
        public Overlay { outlines = List.copyOf(outlines); }
    }
}

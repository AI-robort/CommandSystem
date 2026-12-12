package org.blackhuhu.commandsystem.subsystem.html.tree.render;

import net.minecraft.client.gui.GuiGraphics;
import org.blackhuhu.commandsystem.api.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.html.tree.data.ValueSource;
import org.blackhuhu.commandsystem.api.html.tree.render.RenderMethod;
import org.blackhuhu.commandsystem.api.html.tree.render.RenderSlot;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.util.infrastructure.ProducerStamp;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 基础绘制方法可共享，槽和有效样式只属于当前节点的一次发布。 */
public final class BasicRenders {
    private static final SimpleSlotDraft BACKGROUND = new SimpleSlotDraft("background", "background-color");
    private static final SimpleSlotDraft TEXT = new SimpleSlotDraft("text", "text");
    private static final SimpleSlotDraft BORDER = new SimpleSlotDraft("border-color", "border-color");
    private static final Background FILL = new Background();
    private static final Text LABEL = new Text();
    private static final Border EDGE = new Border();

    private BasicRenders() {}

    public static RenderMethod method(String key) {
        return switch (key) {
            case "background", "background-color" -> FILL;
            case "text" -> LABEL;
            case "border-color" -> EDGE;
            default -> throw new IllegalArgumentException("未知基础绘制方法 " + key);
        };
    }

    /** 由数据帧在属性求值后调用。文字默认占据整个 frame。 */
    public static List<RenderSlot> slots(Map<String, String> values) {
        return slots(values, null, null);
    }

    /** 内容窗口相对 frame，画布相对窗口。背景和边框始终覆盖整个 frame。 */
    public static List<RenderSlot> slots(Map<String, String> values, RenderArea window, RenderArea canvas) {
        String background = values.getOrDefault("background-color", values.get("background"));
        String text = values.getOrDefault("text", values.get("value"));
        String border = values.get("border-color");
        if (background == null && text == null && border == null) return List.of();
        var style = Map.copyOf(values);
        var clock = new ProducerStamp();
        clock.now();
        var stamp = new SimpleRenderSlot.Revision(clock.value());
        var slots = new ArrayList<RenderSlot>(3);
        if (background != null) slots.add(new SimpleRenderSlot(BACKGROUND, -100, FILL,
                new Source(background, style, window, canvas, stamp, BasicColors.parse(background, 0))));
        if (text != null) slots.add(new SimpleRenderSlot(TEXT, 10, LABEL,
                new Source(text, style, window, canvas, stamp, BasicColors.parse(style.get("color"), 0xffffffff))));
        if (border != null) {
            borderWidth(style.get("border-width"));
            slots.add(new SimpleRenderSlot(BORDER, 20, EDGE,
                    new Source(border, style, window, canvas, stamp, BasicColors.parse(border, 0))));
        }
        return List.copyOf(slots);
    }

    public static int minWidth(List<RenderSlot> slots, int height) {
        int result = 0;
        for (RenderSlot slot : slots) result = Math.max(result, slot.method().minWidth(height, slot.source()));
        return result;
    }

    public static int minHeight(List<RenderSlot> slots, int width) {
        int result = 0;
        for (RenderSlot slot : slots) result = Math.max(result, slot.method().minHeight(width, slot.source()));
        return result;
    }

    static String pixels(String value) {
        String trimmed = value.trim();
        return trimmed.endsWith("px") ? trimmed.substring(0, trimmed.length() - 2).trim() : trimmed;
    }

    private static int borderWidth(String value) {
        int width = value == null ? 1 : Integer.parseInt(pixels(value));
        if (width < 0) throw new IllegalArgumentException("border-width 不能为负数");
        return width;
    }

    private record Source(String value, Map<String, String> style, RenderArea window, RenderArea canvas,
                          Stamp stamp, int color) implements ValueSource {
        @Override public String property(String key) { return style.get(key); }
    }

    static int color(ValueSource source, boolean text) {
        if (source instanceof Source s) return s.color();
        return text ? BasicColors.parse(source.property("color"), 0xffffffff) : BasicColors.parse(source.value(), 0);
    }

    public static final class Background implements RenderMethod {
        @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick,
                                     RenderArea area, ValueSource source) {
            int color = color(source, false);
            if ((color >>> 24) != 0) graphics.fill(area.x(), area.y(), area.x() + area.w(), area.y() + area.h(), color);
        }
    }

    public static final class Text implements RenderMethod {
        @Override public int minWidth(int height, ValueSource source) { return BasicText.minWidth(source); }
        @Override public int minHeight(int width, ValueSource source) { return BasicText.minHeight(width, source); }

        @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick,
                                     RenderArea area, ValueSource source) {
            renderClipped(graphics, mouseX, mouseY, partialTick, area, area, source);
        }

        @Override public void renderClipped(GuiGraphics graphics, int mouseX, int mouseY, float partialTick,
                                            RenderArea area, RenderArea clip, ValueSource source) {
            RenderArea window = RenderGeometry.translate(source.window(), area.x(), area.y());
            if (window == null) {
                BasicText.draw(graphics, area, clip, source);
                return;
            }
            RenderArea visible = RenderGeometry.intersection(clip, window);
            if (!RenderGeometry.visible(visible)) return;
            RenderArea canvas = RenderGeometry.translate(source.canvas(), window.x(), window.y());
            graphics.enableScissor(visible.x(), visible.y(), visible.x() + visible.w(), visible.y() + visible.h());
            try {
                BasicText.draw(graphics, RenderGeometry.visible(canvas) ? canvas : window, visible, source);
            } finally {
                graphics.disableScissor();
            }
        }
    }

    public static final class Border implements RenderMethod {
        @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick,
                                     RenderArea area, ValueSource source) {
            int width = borderWidth(source.property("border-width"));
            int color = color(source, false);
            if (width == 0 || (color >>> 24) == 0) return;
            int x = area.x(), y = area.y(), right = x + area.w(), bottom = y + area.h();
            // 避免半透明边框的四角或相邻边重叠着色。
            if (2L * width >= Math.min(area.w(), area.h())) {
                graphics.fill(x, y, right, bottom, color);
                return;
            }
            graphics.fill(x, y, right, y + width, color);
            graphics.fill(x, bottom - width, right, bottom, color);
            graphics.fill(x, y + width, x + width, bottom - width, color);
            graphics.fill(right - width, y + width, right, bottom - width, color);
        }
    }
}

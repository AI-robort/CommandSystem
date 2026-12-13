package org.blackhuhu.commandsystem.auto_register.html;

import net.minecraft.client.gui.GuiGraphics;
import org.blackhuhu.commandsystem.api.sub_system.html.register.RegisterRender;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.data.ValueSource;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.render.RenderMethod;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.render.RenderSlot;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree.render.BasicColors;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree.render.BasicText;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree.render.RenderGeometry;

import java.util.List;

/** 基础绘制方法可共享，槽和有效样式只属于当前节点的一次发布。 */
public final class BasicRenders {
    private BasicRenders() {}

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

    public static String pixels(String value) {
        String trimmed = value.trim();
        return trimmed.endsWith("px") ? trimmed.substring(0, trimmed.length() - 2).trim() : trimmed;
    }

    private static int borderWidth(String value) {
        int width = value == null ? 1 : Integer.parseInt(pixels(value));
        if (width < 0) throw new IllegalArgumentException("border-width 不能为负数");
        return width;
    }

    public static int color(ValueSource source, boolean text) {
        return text ? BasicColors.parse(source.property("color"), 0xffffffff) : BasicColors.parse(source.value(), 0);
    }

    @Version("1.0.0")
    @RegisterRender(value = {"background-color", "background"}, order = -100, since = "1.0.0")
    public static final class Background implements RenderMethod {
        @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick,
                                     RenderArea area, ValueSource.Snapshot source) {
            int color = color(source, false);
            if ((color >>> 24) != 0) graphics.fill(area.x(), area.y(), area.x() + area.w(), area.y() + area.h(), color);
        }
    }

    @Version("1.0.0")
    @RegisterRender(value = {"text"}, order = 10, since = "1.0.0")
    public static final class Text implements RenderMethod {
        @Override public int minWidth(int height, ValueSource.Snapshot source) { return BasicText.minWidth(source); }
        @Override public int minHeight(int width, ValueSource.Snapshot source) { return BasicText.minHeight(width, source); }

        @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick,
                                     RenderArea area, ValueSource.Snapshot source) {
            renderClipped(graphics, mouseX, mouseY, partialTick, area, area, source);
        }

        @Override public void renderClipped(GuiGraphics graphics, int mouseX, int mouseY, float partialTick,
                                            RenderArea area, RenderArea clip, ValueSource.Snapshot source) {
            RenderArea window = RenderGeometry.translate(source.window(), area.x(), area.y());
            if (window == null) {
                BasicText.draw(graphics, area, clip, source);
                return;
            }
            RenderArea visible = RenderGeometry.intersection(clip, window);
            if (!RenderGeometry.visible(visible)) return;
            graphics.enableScissor(visible.x(), visible.y(), visible.x() + visible.w(), visible.y() + visible.h());
            try {
                // 限高时在完整的文字平面上绘制，裁剪仍固定在节点内容窗口。
                var text = RenderGeometry.translate(source.canvas(), window.x(), window.y());
                BasicText.draw(graphics, RenderGeometry.visible(text) ? text : window, visible, source);
            } finally {
                graphics.disableScissor();
            }
        }
    }

    @Version("1.0.0")
    @RegisterRender(value = {"border-color"}, order = 20, since = "1.0.0")
    public static final class Border implements RenderMethod {
        @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick,
                                     RenderArea area, ValueSource.Snapshot source) {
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

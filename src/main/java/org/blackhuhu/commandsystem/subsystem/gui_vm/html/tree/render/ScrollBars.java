package org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree.render;

import net.minecraft.client.gui.GuiGraphics;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.ChildBoxes;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.data.ValueSource;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.render.RenderMethod;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.layout.SimpleLayoutEngine;

/** 只根据已发布的画布偏移画滚动条。绘制不调整偏移，也不触发重新排布。 */
record ScrollBars(Axis horizontal, Axis vertical) implements ValueSource.Snapshot {
    @Override public ValueSource.Snapshot snapshot() { return this; }
    private static final Stamp STATIC = new SimpleRenderSlot.Revision(0);

    static ScrollBars of(ChildBoxes box) {
        RenderArea window = box.window();
        RenderArea canvas = box instanceof SimpleLayoutEngine.Target target ? target.scrollArea() : box.canvas();
        if (!RenderGeometry.visible(window) || canvas == null
                || canvas.w() <= window.w() && canvas.h() <= window.h()) return null;
        var values = box.values();
        String common = values.getOrDefault("overflow", "auto");
        boolean x = canvas.w() > window.w() && "auto".equals(values.getOrDefault("overflow-x", common));
        boolean y = canvas.h() > window.h() && "auto".equals(values.getOrDefault("overflow-y", common));
        if (!x && !y) return null;
        int bar = RenderGeometry.scrollbarWidth(window);
        Axis horizontal = x ? axis(new RenderArea(0, window.h() - bar, window.w() - (y ? bar : 0), bar),
                window.w(), canvas.w(), canvas.x(), true) : null;
        Axis vertical = y ? axis(new RenderArea(window.w() - bar, 0, bar, window.h() - (x ? bar : 0)),
                window.h(), canvas.h(), canvas.y(), false) : null;
        return new ScrollBars(horizontal, vertical);
    }

    record Axis(RenderArea track, RenderArea thumb) {}

    private static Axis axis(RenderArea track, int window, int canvas, int offset, boolean horizontal) {
        int length = horizontal ? track.w() : track.h();
        if (length <= 0) return null;
        int thumb = Math.min(length, Math.max(8, (int) Math.round((double) length * window / canvas)));
        int position = (int) Math.round(-(double) offset * (length - thumb) / (canvas - window));
        RenderArea area = horizontal ? new RenderArea(track.x() + position, track.y(), thumb, track.h())
                : new RenderArea(track.x(), track.y() + position, track.w(), thumb);
        return new Axis(track, area);
    }

    @Override public String value() { return ""; }
    @Override public Stamp stamp() { return STATIC; }

    static final RenderMethod METHOD = (graphics, mouseX, mouseY, partialTick, area, source) -> {
        var bars = (ScrollBars) source;
        paint(graphics, area, bars.horizontal);
        paint(graphics, area, bars.vertical);
    };

    private static void paint(GuiGraphics graphics, RenderArea area, Axis axis) {
        if (axis == null) return;
        RenderArea track = RenderGeometry.translate(axis.track(), area.x(), area.y());
        RenderArea thumb = RenderGeometry.translate(axis.thumb(), area.x(), area.y());
        graphics.fill(track.x(), track.y(), track.x() + track.w(), track.y() + track.h(), 0x88000000);
        graphics.fill(thumb.x(), thumb.y(), thumb.x() + thumb.w(), thumb.y() + thumb.h(), 0xffb0b0b0);
    }
}

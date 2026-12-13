package org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree.render;

import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;

import java.util.Objects;

/** 相对画布和屏幕坐标之间的只读转换。 */
public final class RenderGeometry {
    private RenderGeometry() {}

    static RenderArea area(RenderArea area) {
        Objects.requireNonNull(area, "area");
        if (area.w() < 0 || area.h() < 0) throw new IllegalArgumentException("区域宽高不能为负数");
        Math.addExact(area.x(), area.w());
        Math.addExact(area.y(), area.h());
        return area;
    }

    public static RenderArea translate(RenderArea area, int originX, int originY) {
        if (area == null) return null;
        return area(new RenderArea(Math.addExact(originX, area.x()), Math.addExact(originY, area.y()), area.w(), area.h()));
    }

    public static RenderArea intersection(RenderArea a, RenderArea b) {
        area(a);
        area(b);
        int x = Math.max(a.x(), b.x());
        int y = Math.max(a.y(), b.y());
        int right = Math.min(a.x() + a.w(), b.x() + b.w());
        int bottom = Math.min(a.y() + a.h(), b.y() + b.h());
        return new RenderArea(x, y, right > x ? right - x : 0, bottom > y ? bottom - y : 0);
    }

    public static int scrollbarWidth(RenderArea window) {
        return Math.min(4, Math.min(window.w(), window.h()));
    }

    public static boolean visible(RenderArea area) {
        return area != null && area.w() > 0 && area.h() > 0;
    }
}

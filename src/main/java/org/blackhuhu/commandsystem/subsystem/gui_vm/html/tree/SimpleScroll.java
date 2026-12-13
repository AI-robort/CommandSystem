package org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree;

import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderBox;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.layout.SimpleLayoutEngine;

import java.util.IdentityHashMap;
import java.util.Map;

/** 输入期间只累计目标位置。更新帧排布后在新窗口内夹紧，不为滚轮重新测量整树。 */
final class SimpleScroll {
    private static final int WHEEL_STEP = 16;
    private final Map<SimpleLayoutEngine.Target, RenderArea> pending = new IdentityHashMap<>();

    synchronized boolean pending() { return !pending.isEmpty(); }

    synchronized boolean post(RenderBox hit, double dx, double dy) {
        if (!Double.isFinite(dx) || !Double.isFinite(dy)) return false;
        for (RenderBox box = hit; box != null; box = box.parent()) {
            if (!(box instanceof SimpleLayoutEngine.Target target)) continue;
            RenderArea canvas = pending.getOrDefault(target, target.canvas());
            RenderArea window = target.window();
            boolean horizontal = canvas.w() > window.w() && enabled(box, "overflow-x");
            boolean vertical = canvas.h() > window.h() && enabled(box, "overflow-y");
            double step = !vertical && dx == 0 ? dy : dx;
            int x = horizontal ? offset(canvas.x() + step * WHEEL_STEP, window.w(), canvas.w()) : canvas.x();
            int y = vertical ? offset(canvas.y() + dy * WHEEL_STEP, window.h(), canvas.h()) : canvas.y();
            if (x == canvas.x() && y == canvas.y()) continue;
            pending.put(target, new RenderArea(x, y, canvas.w(), canvas.h()));
            return true;
        }
        return false;
    }

    synchronized void apply(SimpleRenderRoot next) {
        pending.forEach((old, request) -> {
            SimpleLayoutEngine.Target target = old instanceof SimpleRenderNode node
                    ? next.version.nodes.get(node.identity()) : next.container;
            if (target == null) return;
            RenderArea current = target.canvas(), window = target.window();
            int x = current.w() > window.w() && enabled(target, "overflow-x")
                    ? offset(request.x(), window.w(), current.w()) : current.x();
            int y = current.h() > window.h() && enabled(target, "overflow-y")
                    ? offset(request.y(), window.h(), current.h()) : current.y();
            target.layout(target.frame(), window, new RenderArea(x, y, current.w(), current.h()));
        });
        pending.clear();
    }

    private static int offset(double next, int window, int content) {
        return (int) Math.round(Math.max(window - content, Math.min(0, next)));
    }

    private static boolean enabled(RenderBox box, String axis) {
        var values = box.values();
        return "auto".equals(values.getOrDefault(axis, values.getOrDefault("overflow", "auto")));
    }
}

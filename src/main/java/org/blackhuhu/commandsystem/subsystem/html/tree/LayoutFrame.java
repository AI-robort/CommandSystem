package org.blackhuhu.commandsystem.subsystem.html.tree;

import net.minecraft.locale.Language;
import org.blackhuhu.commandsystem.api.subsystem.html.HtmlRegistry;
import org.blackhuhu.commandsystem.api.subsystem.html.file.FileNode;
import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderArea;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.LayoutMethod;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 一次更新独占的几何草稿。先向下分宽，再向上收集高度，最后把相对位置换成屏幕区域。 */
final class LayoutFrame {
    private final HtmlRegistry registry;
    final RenderArea viewport;
    private final List<Box> roots;
    private final List<Box> order = new ArrayList<>();
    private boolean sameFont;

    LayoutFrame(HtmlRegistry registry, int width, int height) {
        this.registry = registry;
        viewport = new RenderArea(0, 0, width, height);
        roots = new ArrayList<>();
    }

    Box append(Box parent, CompiledNode compiled, PageNode old) {
        var box = new Box(compiled, parent, old);
        (parent == null ? roots : parent.children).add(box);
        order.add(box);
        return box;
    }

    List<Box> arrange(PageView before) {
        sameFont = before != null && before.language == Language.getInstance();
        boolean reuse = sameFont && viewport.equals(before.viewport)
                && order.size() == before.paint.size();
        for (int i = 0; reuse && i < order.size(); i++) {
            var box = order.get(i);
            var old = before.paint.get(i);
            reuse = box.old == old && box.compiled.sameLayout(old.compiled)
                    && box.measure(old.window.w()) == old.measured;
        }
        if (reuse) {
            for (var box : order) {
                box.area = box.old.getArea();
                box.reusedWindow = box.old.window;
            }
        } else {
            // 后置步骤也可以改变子宽度。下一轮按照最终宽度重新测量，拒绝不收敛的候选。
            for (int pass = 0; ; pass++) {
                if (pass > 8) throw new IllegalStateException("HTML 排布宽度没有收敛");
                int y = 0;
                for (var root : roots) y = Math.max(y, root.place(y));
                boolean done = true;
                for (var box : order) {
                    if (box.measuredWidth != box.window().w()) {
                        box.finalWidth = box.area.w();
                        done = false;
                    }
                }
                if (done) break;
                for (var box : order) {
                    box.area = null;
                    box.plan = null;
                    box.allocated = -1;
                }
            }
        }
        return roots;
    }

    final class Box extends NodeData implements LayoutMethod.Box {
        final CompiledNode compiled;
        final List<Box> children = new ArrayList<>();
        private final Box parent;
        private final PageNode old;
        private RenderArea area;
        private RenderArea reusedWindow;
        BoxLayout plan;
        int allocated = -1;
        private int measuredWidth = -1;
        private int finalWidth = -1;
        int measured;

        Box(CompiledNode compiled, Box parent, PageNode old) {
            super(compiled.data().fields, compiled.data().getStates());
            this.compiled = compiled;
            this.parent = parent;
            this.old = old;
        }

        @Override public FileNode getNode() { return compiled.file(); }
        @Override public List<LayoutMethod.Box> children() { return Collections.unmodifiableList(children); }

        @Override public RenderArea getAvailableArea() {
            if (parent == null) return viewport;
            var outer = parent.window();
            int height = parent.heightKnown() ? outer.h() : parent.getAvailableArea().h();
            return new RenderArea(0, 0, outer.w(), height);
        }

        boolean hidden() { return plan != null && plan.hidden; }
        private boolean heightKnown() { return plan == null ? getArea().h() > 0 : plan.definite(); }
        int heightReference() {
            return parent == null ? viewport.h() : parent.heightKnown() ? parent.window().h() : -1;
        }

        RenderArea window() {
            if (reusedWindow != null) return reusedWindow;
            var bounds = getArea();
            return plan == null ? new RenderArea(0, 0, bounds.w(), bounds.h()) : plan.window(bounds);
        }

        @Override public RenderArea getArea() {
            return area == null ? new RenderArea(0, 0, getAvailableArea().w(), 0) : area;
        }

        @Override public void setArea(RenderArea area) {
            if (area.w() < 0 || area.h() < 0) throw new IllegalArgumentException("HTML 区域宽高不能为负");
            this.area = area;
        }

        private int measure(int width) {
            if (measuredWidth == width) return measured;
            measuredWidth = width;
            if (sameFont && old != null && old.window.w() == width && old.compiled.data() == compiled.data()
                    && old.compiled.renders() == compiled.renders()) return measured = old.measured;
            measured = 0;
            for (var function : compiled.renders()) {
                int height = function.minHeight(compiled.data(), width);
                if (height < 0) throw new IllegalArgumentException("渲染函数返回负高度");
                measured = Math.max(measured, height);
            }
            return measured;
        }

        private void steps(boolean afterChildren) {
            compiled.layouts().forEach((key, method) -> {
                if (registry.layouts().declaration(key).orElseThrow().afterChildren() == afterChildren)
                    method.layout(this);
            });
        }

        private int place(int y) {
            if (area == null) area = new RenderArea(0, y, allocated < 0 ? getAvailableArea().w() : allocated, 0);
            steps(false);
            if (hidden()) {
                collapse();
                return y;
            }
            if (finalWidth >= 0) area = new RenderArea(area.x(), area.y(), finalWidth, area.h());
            int minimum = measure(window().w());
            int bottom = 0;
            for (var child : children) bottom = Math.max(bottom, child.place(plan == null ? bottom : 0));
            if (area.h() == 0 && (plan == null || !plan.definite()))
                area = new RenderArea(area.x(), area.y(), area.w(), Math.max(bottom, minimum));
            steps(true);
            return plan == null ? Math.addExact(area.y(), area.h()) : plan.end(area);
        }

        private void collapse() {
            area = new RenderArea(0, 0, 0, 0);
            measuredWidth = measured = 0;
            for (var child : children) child.collapse();
        }
    }
}

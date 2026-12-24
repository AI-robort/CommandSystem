package org.blackhuhu.commandsystem.subsystem.html.tree;

import net.minecraft.locale.Language;
import org.blackhuhu.commandsystem.api.subsystem.html.HtmlRegistry;
import org.blackhuhu.commandsystem.api.subsystem.html.file.FileNode;
import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderArea;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.LayoutMethod;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** 一次更新独占的几何草稿。先向下分宽，再向上收集高度，最后把相对位置换成屏幕区域。 */
final class LayoutFrame {
    private final HtmlRegistry registry;
    final RenderArea viewport;
    private final List<Box> roots;
    private final List<Box> order = new ArrayList<>();
    private boolean sameFont;
    private PageView.Patch patch;
    int placements;

    LayoutFrame(HtmlRegistry registry, int width, int height) {
        this.registry = registry;
        viewport = new RenderArea(0, 0, width, height);
        roots = new ArrayList<>();
    }

    int size() { return order.size(); }

    Box append(Box parent, CompiledNode compiled, PageView.Item old) {
        var box = new Box(order.size(), compiled, parent, old);
        (parent == null ? roots : parent.children).add(box);
        order.add(box);
        return box;
    }

    List<Box> arrange(PageView before) {
        sameFont = before != null && before.language == Language.getInstance();
        boolean reuse = sameFont && viewport.equals(before.viewport)
                && order.size() == before.byId.size();
        for (int i = 0; reuse && i < order.size(); i++) {
            var box = order.get(i);
            var old = before.item(i);
            reuse = box.old == old && box.compiled.sameLayout(old.compiled())
                    && box.measure(old.box().window().w()) == old.box().measured();
        }
        if (reuse) {
            for (var box : order) box.restore();
        } else {
            if (sameFont && viewport.equals(before.viewport)) {
                for (var box : order.reversed()) box.stable = box.canReuseTree(before);
            }
            settle(() -> {
                int y = 0;
                for (var root : roots) y = Math.max(y, root.place(y));
            });
        }
        return roots;
    }

    /** 后置步骤可能再次修改子宽度。整树和局部都按最终内容宽度重新测量。 */
    private void settle(Runnable arrange) {
        for (int pass = 0; pass <= 8; pass++) {
            arrange.run();
            boolean done = true;
            for (var box : order) {
                if (box.measuredWidth == box.window().w()) continue;
                box.finalWidth = box.area.w();
                for (var cursor = box; cursor != null; cursor = cursor.parent) cursor.retry = true;
                done = false;
            }
            if (done) return;
            order.forEach(Box::reset);
        }
        throw new IllegalStateException("HTML 排布宽度没有收敛");
    }

    /** 先处理深处实际需要测量的节点。占位没有变化时在本层停止，同一个父容器只入队一次。 */
    void reflow(PageView.Patch changes, Set<Integer> dirty) throws InterruptedException {
        if (dirty.isEmpty()) return;
        sameFont = true;
        patch = changes;
        var pending = new TreeSet<Integer>(Collections.reverseOrder());
        pending.addAll(dirty);
        var containers = new HashSet<Integer>();
        var geometry = new TreeSet<Integer>();
        boolean rootsMoved = false;
        while (!pending.isEmpty()) {
            if (Thread.interrupted()) throw new InterruptedException();
            int index = pending.pollFirst();
            var item = patch.item(index);
            var prior = item.box();
            if (prior.available() == null) continue; // 祖先处于 display:none，重新显示时再测量。
            order.clear();
            var root = draft(index, null);
            if (!containers.contains(index) && root.compiled.sameLayout(root.old.compiled())
                    && root.measure(prior.window().w()) == prior.measured()) continue;
            settle(() -> {
                root.available = prior.available();
                root.reference = prior.heightReference();
                root.allocated = prior.allocated();
                root.place(prior.origin());
            });

            boolean same = root.natural.equals(prior.natural())
                    && (root.plan == null ? prior.plan() == null : root.plan.sameFootprint(prior.plan()));
            if (same) root.area = prior.area(); // 保留外层赋予的位置和伸展高度。
            if (item.parent() < 0) rootsMoved |= !same;
            else if (!same || dirty.contains(index) && root.affectsParent()) {
                containers.add(item.parent());
                pending.add(item.parent());
            }
            for (var box : order) {
                var old = patch.item(box.index);
                var placement = box.placement();
                if (placement == old.box()) continue;
                patch.put(box.index, old.resize(placement));
                if (!old.box().area().equals(placement.area()) || !old.box().window().equals(placement.window()))
                    geometry.add(box.index);
            }
        }

        if (rootsMoved) positionRoots(geometry);
        project(geometry);
    }

    private void positionRoots(Set<Integer> geometry) {
        int y = 0;
        for (int index : patch.original.roots) {
            var item = patch.item(index);
            var box = item.box();
            if (box.plan() != null && box.plan().hidden) continue;
            if (box.origin() != y) {
                box = box.offset(y);
                patch.put(index, item.resize(box));
                geometry.add(index);
            }
            y = box.plan() == null ? Math.addExact(box.area().y(), box.area().h()) : box.plan().end(box.area());
        }
    }

    /** 屏幕偏移和裁剪由上到下更新，只有内容原点或可见窗口变化才继续到下一层。 */
    private void project(TreeSet<Integer> geometry) throws InterruptedException {
        while (!geometry.isEmpty()) {
            if (Thread.interrupted()) throw new InterruptedException();
            int index = geometry.pollFirst();
            var old = patch.item(index);
            var owner = old.parent() < 0 ? null : patch.item(old.parent());
            var next = PageView.Item.placed(old.compiled(), old.parent(), old.children(), old.blocked(), old.box(),
                    owner, viewport);
            if (!next.equals(old)) patch.put(index, next);
            if (!next.content().equals(old.content()) || !next.clip().equals(old.clip()))
                for (int child : old.children()) geometry.add(child);
        }
    }

    private Box draft(int index, Box parent) {
        var box = new Box(index, patch.item(index).compiled(), parent, patch.original.item(index));
        order.add(box);
        return box;
    }

    final class Box extends NodeData implements LayoutMethod.Box {
        final int index;
        final CompiledNode compiled;
        final List<Box> children = new ArrayList<>();
        private final Box parent;
        private final PageView.Item old;
        private RenderArea area, natural, available;
        private int reference, origin;
        private PageView.Placement reused;
        private boolean stable, retry;
        BoxLayout plan;
        int allocated = -1;
        private int measuredWidth = -1;
        private int finalWidth = -1;
        int measured;

        Box(int index, CompiledNode compiled, Box parent, PageView.Item old) {
            super(compiled.data().fields, compiled.data().getStates());
            this.index = index;
            this.compiled = compiled;
            this.parent = parent;
            this.old = old;
        }

        private void reset() {
            area = natural = available = null;
            plan = null;
            reused = null;
            allocated = -1;
        }

        /** 作用域增删导致下标移动时，稳定键仍可识别没有变化的分支。 */
        private boolean canReuseTree(PageView before) {
            if (old == null || !compiled.sameLayout(old.compiled()) || old.children().length != children.size())
                return false;
            for (int i = 0; i < children.size(); i++) {
                var child = children.get(i);
                if (!child.stable || child.old != before.item(old.children()[i])) return false;
            }
            return measure(old.box().window().w()) == old.box().measured();
        }

        private void restore() {
            reused = patch == null ? old.box() : patch.item(index).box();
            area = reused.area();
            natural = reused.natural();
            origin = reused.origin();
            plan = reused.plan();
            allocated = reused.allocated();
            reference = reused.heightReference();
            available = reused.available();
            measured = reused.measured();
            measuredWidth = reused.window().w();
        }

        private void restoreChildren() {
            for (var child : children) {
                child.restore();
                child.restoreChildren();
            }
        }

        private boolean affectsParent() {
            // 即使当前像素尺寸恰好相同，横排中从自动分宽切到定宽也可能影响其余列。
            for (String key : List.of("width", "min-width", "max-width", "display"))
                if (!NodeData.same(old.compiled().data().get(key).orElse(null), get(key).orElse(null))) return true;
            return false;
        }

        private void expand() {
            if (patch == null || !children.isEmpty()) return;
            for (var index : old.children()) {
                var child = draft(index, this);
                if (reused != null) child.restore();
                children.add(child);
            }
        }

        @Override public FileNode getNode() { return compiled.file(); }
        @Override public List<LayoutMethod.Box> children() {
            expand();
            return Collections.unmodifiableList(children);
        }

        @Override public RenderArea getAvailableArea() {
            if (available != null) return available;
            if (parent == null) return viewport;
            var outer = parent.window();
            int height = parent.heightKnown() ? outer.h() : parent.getAvailableArea().h();
            return new RenderArea(0, 0, outer.w(), height);
        }

        boolean hidden() { return plan != null && plan.hidden; }
        private boolean heightKnown() { return plan == null ? getArea().h() > 0 : plan.definite(); }
        int heightReference() {
            if (available != null) return reference;
            return parent == null ? viewport.h() : parent.heightKnown() ? parent.window().h() : -1;
        }

        RenderArea window() {
            if (reused != null && area.equals(reused.area())) return reused.window();
            var bounds = getArea();
            return plan == null ? new RenderArea(0, 0, bounds.w(), bounds.h()) : plan.window(bounds);
        }

        PageView.Placement placement() {
            if (reused != null && area.equals(reused.area())) return reused;
            return new PageView.Placement(area, window(), natural, measured, plan, allocated, available, reference, origin);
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
            if (sameFont && old != null && old.box().window().w() == width && old.compiled().data() == compiled.data()
                    && old.compiled().renders() == compiled.renders()) return measured = old.box().measured();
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
            origin = y;
            reference = heightReference();
            available = getAvailableArea();
            if (!retry && (patch != null && parent != null || stable) && area == null) {
                var cached = patch == null ? old.box() : patch.item(index).box();
                if (available.equals(cached.available()) && reference == cached.heightReference()
                        && allocated == cached.allocated()) {
                    plan = cached.plan();
                    measured = cached.measured();
                    area = natural = cached.origin() == y ? cached.natural() : cached.offset(y).natural();
                    measuredWidth = window().w();
                    if (cached.origin() == y) reused = cached;
                    if (patch == null) restoreChildren();
                    return hidden() ? y : plan == null ? Math.addExact(area.y(), area.h()) : plan.end(area);
                }
            }
            placements++;
            expand();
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
            natural = area;
            return plan == null ? Math.addExact(area.y(), area.h()) : plan.end(area);
        }

        private void collapse() {
            area = natural = new RenderArea(0, 0, 0, 0);
            measuredWidth = measured = 0;
            expand();
            for (var child : children) child.collapse();
        }
    }
}

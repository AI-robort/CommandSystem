package org.blackhuhu.commandsystem.subsystem.html.tree;

import org.blackhuhu.commandsystem.api.gui_vm.OperationFrame;
import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterLayout;
import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderArea;
import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderValues;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.LayoutMethod;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.html.builtin.Length;
import org.blackhuhu.commandsystem.subsystem.html.builtin.Styles;

import java.util.ArrayList;

import static java.lang.Math.addExact;

/** 一次候选排布中的盒模型。尺寸包含内边距和边框，外边距只占用父容器的流式空间。 */
final class BoxLayout {
    private static final String SCROLL = "scrollTop";
    private int scrollLimit;
    private record Insets(int top, int right, int bottom, int left) {
        static final Insets ZERO = new Insets(0, 0, 0, 0);

        static Insets read(RenderValues values, String name, int width, int border) {
            var edges = values.get(name, Length.Edges.class).orElse(Length.Edges.EMPTY);
            return new Insets(
                    addExact(border, edge(values, name + "-top", edges.top(), width)),
                    addExact(border, edge(values, name + "-right", edges.right(), width)),
                    addExact(border, edge(values, name + "-bottom", edges.bottom(), width)),
                    addExact(border, edge(values, name + "-left", edges.left(), width)));
        }

        private static int edge(RenderValues values, String key, Length base, int width) {
            return values.get(key, Length.class).orElse(base).pixels(width, 0);
        }

        int horizontal() { return addExact(left, right); }
        int vertical() { return addExact(top, bottom); }
    }

    final boolean hidden;
    private final boolean row;
    private final Insets margin;
    private final Insets padding;
    private final int gap, height, minHeight, maxHeight;
    private final String align, justify;

    private BoxLayout(LayoutFrame.Box box) {
        var outer = box.getAvailableArea();
        String display = box.get("display", String.class).orElse("block");
        hidden = display.equals("none");
        row = box.get("direction", String.class).orElse(display.equals("flex") ? "row" : "column").equals("row");
        justify = box.get("justify-content", String.class).orElse("start");
        align = box.get("align-items", String.class).orElse("start");
        margin = hidden ? Insets.ZERO : Insets.read(box, "margin", outer.w(), 0);
        int border = box.get("border-width", Integer.class).orElse(box.get("border-color").isPresent() ? 1 : 0);
        padding = hidden ? Insets.ZERO : Insets.read(box, "padding", outer.w(), border);
        int reference = box.heightReference();
        height = hidden ? 0 : length(box, "height", reference, -1);
        minHeight = length(box, "min-height", reference, 0);
        maxHeight = length(box, "max-height", reference, Integer.MAX_VALUE);
        int free = Math.max(0, outer.w() - margin.horizontal());
        int width = hidden ? 0 : width(box, outer.w(), box.allocated < 0 ? free : box.allocated);
        var prior = box.getArea();
        box.setArea(new RenderArea(addExact(prior.x(), margin.left), addExact(prior.y(), margin.top),
                width, height < 0 || hidden ? 0 : clamp(height)));
        gap = length(box, "gap", Math.max(0, width - padding.horizontal()), 0);
    }

    private static int length(RenderValues box, String key, int limit, int fallback) {
        return box.get(key, Length.class).orElse(Length.AUTO).pixels(limit, fallback);
    }

    private static int width(RenderValues child, int limit, int fallback) {
        int width = length(child, "width", limit, fallback);
        if (width < 0) return -1;
        return Math.max(length(child, "min-width", limit, 0),
                Math.min(width, length(child, "max-width", limit, Integer.MAX_VALUE)));
    }

    private int clamp(int value) { return Math.max(minHeight, Math.min(maxHeight, value)); }
    boolean definite() { return height >= 0; }

    boolean sameFootprint(BoxLayout other) {
        return other != null && hidden == other.hidden && margin.equals(other.margin) && definite() == other.definite();
    }

    RenderArea window(RenderArea area) {
        return new RenderArea(Math.min(padding.left, area.w()), Math.min(padding.top, area.h()),
                Math.max(0, area.w() - padding.horizontal()), Math.max(0, area.h() - padding.vertical()));
    }

    private record Automatic(LayoutFrame.Box box, int min, int max) {
        int clamp(int width) { return Math.max(min, Math.min(width, max)); }
    }

    /** 先扣除固定尺寸和间距，再求满足 min/max 的最大均分值。剩余像素按文档顺序分配。 */
    private void distribute(LayoutFrame.Box box) {
        if (hidden || !row) return;
        int width = window(box.getArea()).w();
        var automatic = new ArrayList<Automatic>();
        int count = 0;
        long remaining = width;
        for (var child : box.children) {
            if ("none".equals(child.get("display", String.class).orElse(null))) continue;
            if (count++ != 0) remaining -= gap;
            remaining -= Insets.read(child, "margin", width, 0).horizontal();
            int fixed = width(child, width, -1);
            if (fixed < 0) automatic.add(new Automatic(child, length(child, "min-width", width, 0),
                    length(child, "max-width", width, Integer.MAX_VALUE)));
            else remaining -= fixed;
        }
        if (automatic.isEmpty()) return;
        int low = 0, high = (int) Math.max(0, remaining);
        while (low < high) {
            int share = low + (int) (((long) high - low + 1) / 2);
            long total = 0;
            for (var child : automatic) total += child.clamp(share);
            if (total > remaining) high = share - 1;
            else low = share;
        }
        for (var child : automatic) {
            child.box.allocated = child.clamp(low);
            remaining -= child.box.allocated;
        }
        for (var child : automatic) {
            if (remaining <= 0) break;
            if (child.box.allocated == low && low < child.max) {
                child.box.allocated++;
                remaining--;
            }
        }
    }

    private static Insets margin(LayoutFrame.Box child) {
        return child.plan == null ? Insets.ZERO : child.plan.margin;
    }

    private int extent(LayoutFrame.Box child, boolean horizontal) {
        var area = child.getArea();
        var edges = margin(child);
        return horizontal ? addExact(area.w(), edges.horizontal()) : addExact(area.h(), edges.vertical());
    }

    private void arrange(LayoutFrame.Box box) {
        var area = box.getArea();
        int main = 0, cross = 0, count = 0;
        for (var child : box.children) {
            if (child.hidden()) continue;
            if (count++ > 0) main = addExact(main, gap);
            main = addExact(main, extent(child, row));
            cross = Math.max(cross, extent(child, !row));
        }
        int natural = addExact(Math.max(box.measured, row ? cross : main), padding.vertical());
        int h = height >= 0 ? area.h() : clamp(natural);
        box.setArea(new RenderArea(area.x(), area.y(), area.w(), h));
        var window = window(box.getArea());
        int spare = Math.max(0, (row ? window.w() : window.h()) - main);
        scrollLimit = row || box.get("overflow-y", String.class).orElse("hidden").equals("hidden")
                ? 0 : Math.max(0, main - window.h());
        int cursor = -scroll(box), index = 0;
        for (var child : box.children) {
            if (child.hidden()) continue;
            int extent = extent(child, row);
            int room = Math.max(0, (row ? window.h() : window.w()) - extent(child, !row));
            int shift = offset(align, room, 0, 1);
            int advance = addExact(cursor, offset(justify, spare, index, count));
            var local = child.getArea();
            int childHeight = local.h();
            if (row && align.equals("stretch") && (child.plan == null || !child.plan.definite()))
                childHeight = child.plan == null ? window.h() : child.plan.clamp(addExact(childHeight, room));
            child.setArea(new RenderArea(addExact(local.x(), row ? advance : shift),
                    addExact(local.y(), row ? shift : advance), local.w(), childHeight));
            if (++index < count) cursor = addExact(cursor, addExact(extent, gap));
        }
    }

    private int scroll(RenderValues node) {
        return Math.clamp(node.get(SCROLL, Number.class).map(Number::intValue).orElse(0), 0, scrollLimit);
    }

    /** 标签优先。实际移动后才消费滚轮，滚动到边缘时允许向外层传递。 */
    boolean operate(OperationFrame frame, PageNode.Edit node) {
        if (scrollLimit == 0 || !"onScroll".equals(frame.getKey()) || frame.getData() == null) return false;
        double amount = frame.getData().get("scrollY").map(v -> v.toJava(Number.class).doubleValue()).orElse(0d);
        if (!Double.isFinite(amount) || amount == 0) return false;
        int before = scroll(node);
        double delta = Math.copySign(Math.max(1, Math.abs(amount) * 28), amount);
        int after = Math.clamp(Math.round(before - delta), 0, scrollLimit);
        if (before == after) return false;
        node.put(SCROLL, after);
        return true;
    }

    private static int offset(String alignment, long room, int index, int count) {
        return (int) switch (alignment) {
            case "center" -> room / 2;
            case "end" -> room;
            case "space-between" -> count < 2 ? 0 : room * index / (count - 1);
            case "space-around" -> room * (2L * index + 1) / (2L * count);
            case "space-evenly" -> room * (index + 1) / (count + 1);
            default -> 0;
        };
    }

    int end(RenderArea area) { return addExact(addExact(area.y(), area.h()), margin.bottom); }

    @Version("1.0") @RegisterLayout(value = Styles.BOX, order = -100)
    public static final class Bounds implements LayoutMethod {
        @Override public void layout(Box box) {
            var draft = (LayoutFrame.Box) box;
            draft.plan = new BoxLayout(draft);
            draft.plan.distribute(draft);
        }
    }

    @Version("1.0") @RegisterLayout(value = Styles.FLOW, afterChildren = true, order = -100, dependsOn = SCROLL)
    public static final class Flow implements LayoutMethod {
        @Override public void layout(Box box) {
            var draft = (LayoutFrame.Box) box;
            if (draft.plan != null && !draft.hidden()) draft.plan.arrange(draft);
        }
    }
}

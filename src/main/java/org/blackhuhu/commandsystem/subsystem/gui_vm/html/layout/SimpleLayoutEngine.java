package org.blackhuhu.commandsystem.subsystem.gui_vm.html.layout;

import org.blackhuhu.commandsystem.api.sub_system.html.layout.LayoutEngine;
import org.blackhuhu.commandsystem.api.sub_system.html.layout.LayoutFrame;
import org.blackhuhu.commandsystem.api.sub_system.html.layout.LayoutPhase;
import org.blackhuhu.commandsystem.api.sub_system.html.layout.LayoutPlan;
import org.blackhuhu.commandsystem.api.sub_system.html.layout.LayoutStep;
import org.blackhuhu.commandsystem.api.sub_system.html.layout.LayoutTarget;
import org.blackhuhu.commandsystem.api.sub_system.html.register.HtmlRegister;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.ChildBoxes;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderBox;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 全树流式排布与注册步骤驱动；逐盒访问，RootBox 内部由子作用域另行排布。 */
public final class SimpleLayoutEngine implements LayoutEngine {
    private final HtmlRegister registry;

    public SimpleLayoutEngine(HtmlRegister registry) { this.registry = registry; }

    @Override public void layout(RenderBox root, RenderArea bounds) {
        if (!(root instanceof Target)) throw new IllegalArgumentException("布局入口需要可写容器");
        checkArea(bounds);
        Deque<Work> stack = new ArrayDeque<>();
        Set<RenderBox> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        stack.push(new Work(root, bounds, true, true));
        while (!stack.isEmpty()) {
            Work work = stack.peek();
            if (!work.entered) {
                if (!seen.add(work.box)) throw new IllegalStateException("盒子树重复或成环");
                work.prepare();
            }
            if (work.children.hasNext()) {
                RenderBox child = work.children.next();
                int[] margin = edges(child.values(), "margin", work.contentWidth);
                int left = work.row ? Math.addExact(work.cursor, margin[3]) : margin[3];
                int top = work.row ? margin[0] : Math.addExact(work.cursor, margin[0]);
                int available = inner(work.contentWidth, margin[1], margin[3]);
                stack.push(new Work(child, new RenderArea(left, top, available, work.contentHeight), false, work.definiteHeight));
                work.lastMargin = margin;
                continue;
            }
            work.finish();
            stack.pop();
            if (!stack.isEmpty()) stack.peek().include(work);
        }
    }

    /** 节点和根容器提供几何写入口。内容测量使用当前节点的可用内宽或内高。 */
    public interface Target extends LayoutTarget {
        /** 保留本轮测得的内容高度，供限高后的文字计算可滚动范围。 */
        default void layoutMeasured(RenderArea frame, RenderArea window, RenderArea canvas, int measuredHeight) {
            layout(frame, window, canvas);
        }
        default RenderArea scrollArea() { return canvas(); }
        default void scrollTo(RenderArea area) { layout(frame(), window(), area); }
        default int minWidth(int height) { return 0; }
        default int minHeight(int width) { return 0; }
    }

    /** 子作用域槽位只接收外部边界，内部由对应 Root 自行排布。 */
    public interface Slot extends RenderBox {
        void setFrame(RenderArea frame);
    }

    private final class Work implements LayoutFrame {
        private final RenderBox box;
        private final RenderArea available;
        private final boolean root;
        private final boolean parentDefinite;
        private final Plan plan;
        private Iterator<? extends RenderBox> children = List.<RenderBox>of().iterator();
        private int width;
        private int height;
        private int contentWidth;
        private int contentHeight;
        private int childWidth;
        private int childHeight;
        private int cursor;
        private int gap;
        private int[] padding;
        private int[] lastMargin;
        private boolean entered;
        private boolean row;
        private boolean hidden;
        private boolean definiteHeight;

        private Work(RenderBox box, RenderArea available, boolean root, boolean parentDefinite) {
            this.box = box;
            this.available = available;
            this.root = root;
            this.parentDefinite = parentDefinite;
            this.plan = new Plan(box);
        }

        @Override public LayoutPlan plan() { return plan; }
        @Override public Iterator<? extends RenderBox> children() { return children; }

        private void prepare() {
            Map<String, String> values = box.values();
            String display = values.getOrDefault("display", "block");
            hidden = display.equals("none");
            padding = edges(values, "padding", available.w());
            width = root ? available.w() : size(values.get("width"), available.w(), true, available.w());
            int declaredHeight = root ? available.h() : size(values.get("height"), available.h(), parentDefinite, -1);
            definiteHeight = declaredHeight >= 0;
            height = Math.max(0, declaredHeight);
            width = clamp(width, values, "width", available.w(), true);
            contentWidth = inner(width, padding[1], padding[3]);
            contentHeight = inner(definiteHeight ? height : available.h(), padding[0], padding[2]);
            plan.scratch.put("autoWidth", !root && !values.containsKey("width"));
            plan.scratch.put("paddingX", Math.addExact(padding[1], padding[3]));
            plan.scratch.put("availableWidth", available.w());
            plan.scratch.put("availableHeight", available.h());
            plan.scratch.put("width", width);
            plan.scratch.put("height", definiteHeight ? height : -1);
            plan.scratch.put("contentWidth", contentWidth);
            plan.scratch.put("contentHeight", contentHeight);
            while (!plan.done() && plan.phase().order() < LayoutPhase.ARRANGE.order()) {
                if (plan.steps().get(plan.cursor()).apply(box, plan)) break;
                plan.advance();
            }
            width = number(plan.scratch.get("width"), width);
            row = "row".equals(plan.scratch.get("direction"));
            int requestedHeight = number(plan.scratch.get("height"), -1);
            if (requestedHeight >= 0) { height = requestedHeight; definiteHeight = true; }
            // 百分比子盒需要以限制后的可用高度排布。自动高度仍等内容测量完成再限制。
            if (!root && definiteHeight) height = clamp(height, values, "height", available.h(), parentDefinite);
            contentWidth = inner(width, padding[1], padding[3]);
            contentHeight = inner(definiteHeight ? height : available.h(), padding[0], padding[2]);
            if (hidden) { width = 0; height = 0; contentWidth = 0; contentHeight = 0; definiteHeight = true; padding = new int[4]; }
            gap = size(values.get("gap"), contentWidth, true, 0);
            if (box instanceof ChildBoxes container) {
                children = container.children().iterator();
            }
            entered = true;
        }

        private void include(Work work) {
            RenderBox child = work.box;
            if (work.hidden) return;
            RenderArea frame = child.frame();
            if (frame == null) throw new IllegalStateException("子盒排布没有产生几何");
            int flowRight = Math.addExact(work.available.x(), frame.w());
            int flowBottom = Math.addExact(work.available.y(), frame.h());
            childWidth = Math.max(childWidth, Math.addExact(flowRight, lastMargin[1]));
            childHeight = Math.max(childHeight, Math.addExact(flowBottom, lastMargin[2]));
            cursor = Math.addExact(row ? Math.addExact(flowRight, lastMargin[1]) : Math.addExact(flowBottom, lastMargin[2]), gap);
        }

        private void finish() {
            int measured = number(plan.scratch.get("minHeight"), 0);
            if (!definiteHeight) height = Math.addExact(Math.addExact(Math.max(measured, childHeight), padding[0]), padding[2]);
            if (!root && !definiteHeight) height = clamp(height, box.values(), "height", available.h(), parentDefinite);
            if (hidden) height = 0;
            int left = available.x();
            int top = available.y();
            String position = box.values().getOrDefault("position", "static");
            if (position.equals("relative")) {
                left = Math.addExact(left, offset(box.values().get("left"), available.w()));
                top = Math.addExact(top, offset(box.values().get("top"), available.h()));
            }
            RenderArea frame = new RenderArea(left, top, width, height);
            int innerWidth = inner(width, padding[1], padding[3]);
            int innerHeight = inner(height, padding[0], padding[2]);
            int insetX = Math.min(padding[3], width);
            int insetY = Math.min(padding[0], height);
            RenderArea window = new RenderArea(Math.addExact(left, insetX), Math.addExact(top, insetY), innerWidth, innerHeight);
            int canvasWidth = hidden ? 0 : childWidth;
            int canvasHeight = hidden ? 0 : childHeight;
            RenderArea old = box instanceof ChildBoxes container ? container.canvas() : null;
            if (old != null) plan.scratch.put("previousCanvas", old);
            RenderArea canvas = new RenderArea(0, 0, canvasWidth, canvasHeight);
            plan.scratch.put("childrenWidth", childWidth);
            plan.scratch.put("childrenHeight", childHeight);
            plan.scratch.put("frame", frame);
            plan.scratch.put("window", window);
            plan.scratch.put("canvas", canvas);
            while (!plan.done()) {
                LayoutStep step = plan.steps().get(plan.cursor());
                if (step.apply(box, plan)) throw new IllegalStateException("排布步骤在子盒完成后仍然挂起: " + plan.cursor());
                plan.advance();
            }
            write(box, (RenderArea) plan.scratch.get("frame"), (RenderArea) plan.scratch.get("window"),
                    (RenderArea) plan.scratch.get("canvas"), measured);
        }
    }

    private final class Plan implements LayoutPlan {
        private final RenderBox box;
        private Set<String> pending;
        private final Map<String, Object> scratch = new LinkedHashMap<>();
        private int cursor;
        private final List<LayoutStep> steps = new java.util.ArrayList<>();
        private final List<LayoutPhase> phases = new java.util.ArrayList<>();
        private Plan(RenderBox box) {
            this.box = box;
            var fields = new HashSet<>(box.values().keySet());
            // 缺省 display、尺寸和溢出也要经过同一批注册步骤。
            fields.addAll(List.of("display", "width", "overflow"));
            var seen = Collections.newSetFromMap(new IdentityHashMap<LayoutStep, Boolean>());
            for (var entry : registry.layoutRegistrations(fields)) {
                var step = registry.layout(entry.key());
                if (!seen.add(step)) continue;
                steps.add(step);
                phases.add(entry.phase());
            }
        }
        @Override public RenderBox box() { return box; }
        @Override public List<LayoutStep> steps() { return steps; }
        @Override public int cursor() { return cursor; }
        @Override public boolean done() { return cursor >= steps().size(); }
        @Override public Set<String> pending() {
            if (pending == null) pending = new HashSet<>();
            return pending;
        }
        @Override public Map<String, Object> scratch() { return scratch; }
        private LayoutPhase phase() { return phases.get(cursor); }
        @Override public void advance() { if (!done()) cursor++; }
    }

    private static void write(RenderBox box, RenderArea frame, RenderArea window, RenderArea canvas, int measured) {
        checkArea(frame);
        checkArea(window);
        checkArea(canvas);
        if (box instanceof Slot reference) reference.setFrame(frame);
        else if (box instanceof Target target) target.layoutMeasured(frame, window, canvas, measured);
        else throw new IllegalArgumentException("没有盒子几何写入口: " + box.getClass().getName());
    }

    private static int[] edges(Map<String, String> values, String key, int reference) {
        String[] parts = values.getOrDefault(key, "0").trim().split("\\s+");
        if (parts.length > 4) throw new IllegalArgumentException("无效盒边声明: " + key);
        int[] parsed = new int[4];
        for (int index = 0; index < parts.length; index++) parsed[index] = size(parts[index], reference, true, 0);
        int[] result = switch (parts.length) {
            case 1 -> new int[]{parsed[0], parsed[0], parsed[0], parsed[0]};
            case 2 -> new int[]{parsed[0], parsed[1], parsed[0], parsed[1]};
            case 3 -> new int[]{parsed[0], parsed[1], parsed[2], parsed[1]};
            default -> parsed;
        };
        String[] edgeKeys = key.equals("margin")
                ? new String[]{"margin-top", "margin-right", "margin-bottom", "margin-left"}
                : new String[]{"padding-top", "padding-right", "padding-bottom", "padding-left"};
        for (int index = 0; index < 4; index++) result[index] = size(values.get(edgeKeys[index]), reference, true, result[index]);
        return result;
    }

    public static int clamp(int value, Map<String, String> values, String axis, int reference, boolean definite) {
        int minimum = size(values.get(axis.equals("width") ? "min-width" : "min-height"), reference, definite, 0);
        int maximum = size(values.get(axis.equals("width") ? "max-width" : "max-height"), reference, definite, Integer.MAX_VALUE);
        return Math.max(minimum, Math.min(value, maximum));
    }

    private static int size(String value, int reference, boolean definite, int fallback) {
        if (value != null) value = value.trim();
        if (value == null || value.equals("auto") || value.equals("none")) return fallback;
        double result;
        if (value.endsWith("%")) {
            if (!definite) return fallback;
            result = Double.parseDouble(value.substring(0, value.length() - 1)) * reference / 100;
        } else result = Double.parseDouble(value.endsWith("px") ? value.substring(0, value.length() - 2) : value);
        if (!Double.isFinite(result) || result < 0 || result > Integer.MAX_VALUE) throw new IllegalArgumentException("无效尺寸: " + value);
        return (int) Math.round(result);
    }

    private static int offset(String value, int reference) {
        if (value != null && value.startsWith("-")) return -size(value.substring(1), reference, true, 0);
        return size(value, reference, true, 0);
    }
    private static int number(Object value, int fallback) { return value instanceof Number number ? number.intValue() : fallback; }

    private static void checkArea(RenderArea area) {
        if (area.w() < 0 || area.h() < 0) throw new IllegalArgumentException("区域宽高不能为负数");
        Math.addExact(area.x(), area.w());
        Math.addExact(area.y(), area.h());
    }

    private static int inner(int dimension, int first, int second) {
        return Math.max(0, Math.max(0, dimension - first) - second);
    }

    public static int canvasOffset(int content, int window, int previous) {
        if (content < window) return (window - content) / 2;
        return Math.max(window - content, Math.min(0, previous));
    }
}

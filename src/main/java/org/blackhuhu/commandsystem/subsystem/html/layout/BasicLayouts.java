package org.blackhuhu.commandsystem.subsystem.html.layout;

import org.blackhuhu.commandsystem.api.html.layout.LayoutPhase;
import org.blackhuhu.commandsystem.api.html.layout.LayoutPlan;
import org.blackhuhu.commandsystem.api.html.layout.LayoutStep;
import org.blackhuhu.commandsystem.api.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.html.tree.box.RenderBox;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** 本地基础排布步骤。每盒每阶段只执行一次，不随同组属性的数量重复执行。 */
final class BasicLayouts {
    private BasicLayouts() {}

    private record Entry(LayoutPhase phase, LayoutStep step) {}
    private static final List<Entry> ENTRIES = List.of(
            new Entry(LayoutPhase.RESOLVE, BasicLayouts::resolve),
            new Entry(LayoutPhase.MEASURE, BasicLayouts::measure),
            new Entry(LayoutPhase.FINALIZE, BasicLayouts::overflow));
    static final List<LayoutStep> STEPS = ENTRIES.stream().map(Entry::step).toList();

    static LayoutPhase phase(int cursor) { return ENTRIES.get(cursor).phase(); }

    private static boolean resolve(RenderBox box, LayoutPlan plan) {
        Map<String, String> values = box.values();
        String display = values.getOrDefault("display", "block");
        if (!Set.of("block", "none", "flex").contains(display)) {
            throw new IllegalArgumentException("基础 display 仅支持 block / none / flex: " + display);
        }
        String direction = values.getOrDefault("direction", display.equals("flex") ? "row" : "column");
        if (!direction.equals("row") && !direction.equals("column")) {
            throw new IllegalArgumentException("无效 direction: " + direction);
        }
        String position = values.getOrDefault("position", "static");
        if (!position.equals("static") && !position.equals("relative")) {
            throw new IllegalArgumentException("基础 position 仅支持 static / relative: " + position);
        }
        plan.scratch().put("direction", direction);
        return false;
    }

    private static boolean measure(RenderBox box, LayoutPlan plan) {
        Map<String, Object> data = plan.scratch();
        if ("none".equals(box.values().get("display"))) return false;
        if (box instanceof SimpleLayoutEngine.Slot) {
            if (!box.values().containsKey("height")) data.put("height", data.get("availableHeight"));
            return false;
        }
        if (!(box instanceof SimpleLayoutEngine.Target target)) {
            throw new IllegalArgumentException("没有盒子几何写入口: " + box.getClass().getName());
        }

        int contentWidth = (int) data.get("contentWidth");
        if ((boolean) data.get("autoWidth")) {
            int minWidth = target.minWidth((int) data.get("contentHeight"));
            if (minWidth < 0) throw new IllegalArgumentException("内容最小宽度不能为负数");
            int padding = (int) data.get("paddingX");
            int width = Math.max((int) data.get("width"), Math.addExact(minWidth, padding));
            width = SimpleLayoutEngine.clamp(width, box.values(), "width", (int) data.get("availableWidth"), true);
            contentWidth = Math.max(0, width - padding);
            data.put("width", width);
            data.put("contentWidth", contentWidth);
        }
        int minHeight = target.minHeight(contentWidth);
        if (minHeight < 0) throw new IllegalArgumentException("内容最小高度不能为负数");
        data.put("minHeight", minHeight);
        return false;
    }

    private static boolean overflow(RenderBox box, LayoutPlan plan) {
        Map<String, String> values = box.values();
        String common = overflowValue(values, "overflow", "auto");
        boolean horizontal = overflowValue(values, "overflow-x", common).equals("auto");
        boolean vertical = overflowValue(values, "overflow-y", common).equals("auto");
        Map<String, Object> data = plan.scratch();
        RenderArea old = (RenderArea) data.get("previousCanvas");
        RenderArea canvas = (RenderArea) data.get("canvas");
        RenderArea window = (RenderArea) data.get("window");
        int x = horizontal && old != null ? old.x() : 0;
        int y = vertical && old != null ? old.y() : 0;
        if (vertical && values.containsKey("scroll-end") && (old == null || old.h() != canvas.h())) {
            y = window.h() - canvas.h();
        }
        data.put("canvas", new RenderArea(
                SimpleLayoutEngine.canvasOffset(canvas.w(), window.w(), x),
                SimpleLayoutEngine.canvasOffset(canvas.h(), window.h(), y), canvas.w(), canvas.h()));
        return false;
    }

    private static String overflowValue(Map<String, String> values, String key, String fallback) {
        String value = values.getOrDefault(key, fallback);
        if (!value.equals("auto") && !value.equals("hidden")) {
            throw new IllegalArgumentException(key + " 仅支持 auto / hidden: " + value);
        }
        return value;
    }
}

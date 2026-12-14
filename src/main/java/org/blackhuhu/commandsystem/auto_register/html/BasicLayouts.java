package org.blackhuhu.commandsystem.auto_register.html;

import org.blackhuhu.commandsystem.api.sub_system.html.layout.LayoutPhase;
import org.blackhuhu.commandsystem.api.sub_system.html.layout.LayoutPlan;
import org.blackhuhu.commandsystem.api.sub_system.html.layout.LayoutStep;
import org.blackhuhu.commandsystem.api.sub_system.html.register.RegisterLayout;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderBox;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.layout.SimpleLayoutEngine;

import java.util.Map;
import java.util.Set;

/** 本地基础排布步骤。每盒每阶段只执行一次，不随同组属性的数量重复执行。 */
public final class BasicLayouts {
    private BasicLayouts() {}

    @Version("1.0.0")
    @RegisterLayout(value = {"display", "direction", "position", "left", "top", "right", "bottom", "gap", "padding", "padding-left", "padding-top", "padding-bottom", "padding-right", "margin", "margin-top", "margin-right", "margin-bottom", "margin-left"}, phase = LayoutPhase.RESOLVE, since = "1.0.0")
    public static final class Resolve implements LayoutStep {
        @Override public boolean apply(RenderBox box, LayoutPlan plan) {
            return resolve(box, plan);
        }
    }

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

    @Version("1.0.0")
    @RegisterLayout(value = {"width", "height", "min-width", "max-width", "min-height", "max-height"}, phase = LayoutPhase.MEASURE, since = "1.0.0")
    public static final class Measure implements LayoutStep {
        @Override public boolean apply(RenderBox box, LayoutPlan plan) {
            return measure(box, plan);
        }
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

    @Version("1.0.0")
    @RegisterLayout(value = {"overflow", "overflow-x", "overflow-y", "justify-content"}, phase = LayoutPhase.FINALIZE, since = "1.0.0")
    public static final class Overflow implements LayoutStep {
        @Override public boolean apply(RenderBox box, LayoutPlan plan) {
            return overflow(box, plan);
        }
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
        x = SimpleLayoutEngine.canvasOffset(canvas.w(), window.w(), x);
        y = SimpleLayoutEngine.canvasOffset(canvas.h(), window.h(), y);
        // 只分配主轴上的剩余空间。溢出时沿用滚动位置，未声明的容器保持原来的居中行为。
        if ("flex".equals(values.get("display")) && values.containsKey("justify-content")) {
            boolean row = "row".equals(data.get("direction"));
            int free = row ? window.w() - canvas.w() : window.h() - canvas.h();
            if (free > 0) {
                int offset = switch (values.get("justify-content")) {
                    case "flex-start" -> 0;
                    case "flex-end" -> free;
                    default -> free / 2;
                };
                if (row) x = offset;
                else y = offset;
            }
        }
        data.put("canvas", new RenderArea(x, y, canvas.w(), canvas.h()));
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

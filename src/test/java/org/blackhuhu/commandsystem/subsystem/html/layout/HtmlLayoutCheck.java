package org.blackhuhu.commandsystem.subsystem.html.layout;

import org.blackhuhu.commandsystem.api.html.css.CssRule;
import org.blackhuhu.commandsystem.api.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.html.tree.box.RenderBox;
import org.blackhuhu.commandsystem.subsystem.html.css.SimpleCssEngine;
import org.blackhuhu.commandsystem.subsystem.html.css.SimpleCssIdentity;
import org.blackhuhu.commandsystem.subsystem.html.css.SimpleCssParser;
import org.blackhuhu.commandsystem.subsystem.html.css.SimpleCssRuleList;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 在无客户端环境中检查页面样式与排布。 */
public final class HtmlLayoutCheck {
    private HtmlLayoutCheck() {}

    public static void main(String[] args) { run(); }

    public static void run() {
        cascade();
        flow();
        sizing();
    }

    private static void cascade() {
        var parser = new SimpleCssParser();
        var engine = new SimpleCssEngine();
        var base = new SimpleCssRuleList("base.css", parser.parse("""
                panel > group .unit { color: red; }
                icon + button { width: 10px; }
                label ~ button { height: 20px; }
                #select { border: yes; }
                .unit.unit.unit.unit.unit.unit.unit.unit.unit.unit.unit { border: no; }
                .unit { bg: gray; }
                .unit:hover { bg: gold; }
                """));
        var page = new SimpleCssRuleList("page.css", parser.parse(".unit { bg: blue; }"));
        var panel = new SimpleCssIdentity("panel");
        var outer = new SimpleCssIdentity("group");
        var inner = new SimpleCssIdentity("group");
        var button = new SimpleCssIdentity("button", "select", Set.of("unit"));
        panel.addChild(outer);
        outer.addChild(inner);
        inner.addChild(new SimpleCssIdentity("label"));
        var icon = new SimpleCssIdentity("icon");
        inner.addChild(icon);
        inner.addChild(new SimpleCssIdentity(""));
        inner.addChild(button);

        engine.pushRuleList(base);
        engine.pushRuleList(page);
        Map<String, String> declarations = engine.pushIdentity(button, Set.of());
        check(declarations.equals(Map.of("color", "red", "width", "10px", "height", "20px",
                "border", "yes", "bg", "blue")), "组合器回溯、文本兄弟、精确优先级和文件顺序");
        List<CssRule> matched = engine.matchedRules();
        check(button.stamp().value() == 0 && button.declarations().isEmpty(), "纯匹配不改身份");
        check("gold".equals(engine.cascade(matched, Set.of("hover")).get("bg")), "伪类切换复用命中规则");
        expect(IllegalStateException.class, () -> engine.popIdentity(icon));
        engine.popIdentity(button);
        engine.apply(button, Set.of());
        long stamp = button.stamp().value();
        engine.apply(button, Set.of());
        check(stamp != 0 && button.stamp().value() == stamp, "等值声明不推进戳");
        engine.popRuleList(page);
        inner.removeChild(icon);
        engine.apply(button, Set.of());
        check(button.stamp().value() != stamp && "gray".equals(button.declarations().get("bg"))
                && !button.declarations().containsKey("width"), "弹出样式与兄弟移除后重新匹配");
        expect(IllegalArgumentException.class, () -> button.addChild(panel));
        engine.reset();
        check(engine.ruleLists().isEmpty() && engine.currentIdentity() == null, "清理遍历状态");
    }

    private static void flow() {
        var root = new Box(null, Map.of("padding", "4px\t10px", "display", "flex", "gap", "3px"));
        var first = new Box(root, Map.of("width", "25%", "height", "50%"));
        var hidden = new Box(root, Map.of("display", "none", "margin", "100px"));
        var second = new Box(root, Map.of("width", "20px", "height", "10px", "position", "relative",
                "left", "-2px", "top", "1px"));
        var engine = new SimpleLayoutEngine();
        var bounds = new RenderArea(10, 20, 120, 80);
        engine.layout(root, bounds);
        check(root.window.equals(new RenderArea(20, 24, 100, 72)), "窗口内边距和根坐标");
        check(first.frame.equals(new RenderArea(0, 0, 25, 36)), "百分比相对父级内容");
        check(hidden.frame.w() == 0 && hidden.frame.h() == 0, "隐藏节点不占空间");
        check(second.frame.equals(new RenderArea(26, 1, 20, 10)), "横向间距和相对定位");
        check(root.canvas.equals(new RenderArea(26, 18, 48, 36)), "子内容居中，偏移不改变流尺寸");
        root.children.add(first);
        expect(IllegalStateException.class, () -> engine.layout(root, bounds));
        expect(IllegalArgumentException.class, () -> engine.layout(root, new RenderArea(0, 0, -1, 1)));
    }

    private static void sizing() {
        var engine = new SimpleLayoutEngine();
        var root = new Box(null, Map.of("scroll-end", "true"));
        var auto = new Box(root, Map.of("padding", "2", "margin", "1px 3px", "max-width", "60"));
        var measured = new Box(auto, Map.of("height", "50%"));
        measured.minHeight = 15;
        var slot = new Slot(root);
        root.children.add(slot);
        engine.layout(root, new RenderArea(0, 0, 100, 50));
        check(auto.frame.equals(new RenderArea(3, 1, 60, 19)) && measured.frame.h() == 15,
                "父级高度未定，子百分比按自动高度测量");
        check(slot.frame.equals(new RenderArea(0, 21, 100, 50)), "嵌套作用域只排槽位边界");
        check(root.canvas.y() == -21, "滚动至底部");
        root.canvas = new RenderArea(0, -6, 100, 71);
        engine.layout(root, new RenderArea(0, 0, 100, 50));
        check(root.canvas.y() == -6, "内容未变，保留手动滚动");
        root.children.remove(slot);
        engine.layout(root, new RenderArea(0, 0, 100, 50));
        check(root.canvas.y() == 14, "内容缩小后重新居中");
    }

    private static class Box implements SimpleLayoutEngine.Target {
        private final Box parent;
        private final Map<String, String> values;
        private final List<RenderBox> children = new ArrayList<>();
        private RenderArea frame, window, canvas;
        private int minHeight;

        Box(Box parent, Map<String, String> values) {
            this.parent = parent;
            this.values = values;
            if (parent != null) parent.children.add(this);
        }

        @Override public RenderBox parent() { return parent; }
        @Override public RenderArea frame() { return frame; }
        @Override public RenderArea window() { return window; }
        @Override public RenderArea canvas() { return canvas; }
        @Override public Map<String, String> values() { return values; }
        @Override public List<RenderBox> children() { return children; }
        @Override public int minHeight(int width) { return minHeight; }
        @Override public void layout(RenderArea frame, RenderArea window, RenderArea canvas) {
            this.frame = frame;
            this.window = window;
            this.canvas = canvas;
        }
    }

    private static final class Slot implements SimpleLayoutEngine.Slot {
        private final Box parent;
        private RenderArea frame;
        Slot(Box parent) { this.parent = parent; }
        @Override public RenderBox parent() { return parent; }
        @Override public RenderArea frame() { return frame; }
        @Override public Map<String, String> values() { return Map.of(); }
        @Override public void setFrame(RenderArea frame) { this.frame = frame; }
    }

    private static void expect(Class<? extends RuntimeException> type, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException exception) {
            if (type.isInstance(exception)) return;
            throw exception;
        }
        throw new AssertionError("未抛出 " + type.getSimpleName());
    }

    private static void check(boolean result, String message) {
        if (!result) throw new AssertionError(message);
    }
}

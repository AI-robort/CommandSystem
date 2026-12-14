package org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree;

import org.blackhuhu.commandsystem.api.gui_vm.RenderLayer;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiInputFrame;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiInputFrame.Type;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiInputRouter;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.NodeState;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderNode;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderRoot;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.ChildBoxes;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderBox;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.update.ReloadLevel;

import java.lang.ref.WeakReference;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** 每个页面独立持有输入状态。命中只读已发布的几何，伪类由下一次样式更新采纳。 */
abstract class HtmlInput implements RenderLayer {
    private GuiInputRouter.Control control;
    private volatile WeakReference<SimpleRenderNode> hover = new WeakReference<>(null);
    private volatile WeakReference<SimpleRenderNode> focus = new WeakReference<>(null);
    private volatile Map<Integer, WeakReference<SimpleRenderNode>> pressed = Map.of();
    final SimpleScroll scroll = new SimpleScroll();

    abstract boolean inspect(Predicate<RenderRoot> action);
    abstract void inputError(Throwable error);

    /** 由页面的更新帧读取。捕获和悬停沿可跨越子 Root 的父盒链传播。 */
    final Set<NodeState> states(RenderNode node) {
        var states = EnumSet.noneOf(NodeState.class);
        if (includes(hover.get(), node)) states.add(NodeState.HOVER);
        var focusedNode = focus.get();
        if (focusedNode != null && focusedNode.identity() == node.identity()) states.add(NodeState.FOCUS);
        for (var capture : pressed.values()) {
            if (includes(capture.get(), node)) {
                states.add(NodeState.ACTIVE);
                break;
            }
        }
        return Set.copyOf(states);
    }

    private static boolean includes(SimpleRenderNode target, RenderNode node) {
        if (target == null || target.closed()) return false;
        for (RenderBox box = target; box != null; box = box.parent()) if (box instanceof RenderNode item && item.identity() == node.identity()) return true;
        return false;
    }

    private static void dirty(SimpleRenderNode node) {
        if (node != null && !node.closed()) node.root.reloadForest().markNode(node.root, node, ReloadLevel.STYLE);
    }

    private void focus(SimpleRenderNode target) {
        SimpleRenderNode old = focus.get();
        if (old == target) return;
        focus = new WeakReference<>(target);
        dirty(old);
        dirty(target);
    }

    private void capture(int button, SimpleRenderNode target) {
        var before = pressed.get(button);
        var old = before == null ? null : before.get();
        if (old == target && (before == null || target != null)) return;
        var next = new HashMap<>(pressed);
        if (target == null) next.remove(button);
        else next.put(button, new WeakReference<>(target));
        pressed = Map.copyOf(next);
        changed(old, target, HtmlInput::dirty);
        changed(target, old, HtmlInput::dirty);
    }

    private static void changed(SimpleRenderNode from, SimpleRenderNode to, Consumer<SimpleRenderNode> action) {
        for (RenderBox box = from; box != null; box = box.parent()) {
            if (box instanceof SimpleRenderNode node && !node.closed()) {
                if (includes(to, node)) break;
                action.accept(node);
            }
        }
    }

    final void migrate(SimpleRenderRoot next) {
        try {
            if (control != null) control.remap(old -> {
                var node = (SimpleRenderNode) old;
                var replacement = next.version.nodes.get(node.identity());
                return available(replacement) && node.inputInstance() == replacement.inputInstance()
                        ? replacement : null;
            });
        } catch (RuntimeException failure) { inputError(failure); }
        hover = migrate(next, hover);
        focus = migrate(next, focus);
        var captures = new HashMap<Integer,WeakReference<SimpleRenderNode>>();
        pressed.forEach((button, ref) -> captures.put(button, migrate(next, ref)));
        pressed = Map.copyOf(captures);
    }

    private static WeakReference<SimpleRenderNode> migrate(SimpleRenderRoot next, WeakReference<SimpleRenderNode> old) {
        var node = old.get();
        return new WeakReference<>(node == null ? null : next.version.nodes.get(node.identity()));
    }

    final void clearInput() {
        if (control != null) {
            try { control.cancel(); }
            catch (RuntimeException failure) { inputError(failure); }
        }
        if (control != null) resetInput();
    }

    private void resetInput() {
        control = null;
        var oldHover = hover.get();
        var oldFocus = focus.get();
        var oldPressed = pressed;
        hover = new WeakReference<>(null);
        focus = new WeakReference<>(null);
        pressed = Map.of();
        inspect(root -> {
            changed(oldHover, null, HtmlInput::dirty);
            dirty(oldFocus);
            for (var capture : oldPressed.values()) changed(capture.get(), null, HtmlInput::dirty);
            return false;
        });
    }

    @Override public boolean isMouseOver(double x, double y) {
        return isActive() && inspect(root -> hit(root, x, y) != null);
    }

    static boolean available(SimpleRenderNode node) {
        if (node == null || "none".equals(node.values().get("pointer-events"))) return false;
        for (RenderBox box = node; box != null; box = box.parent()) {
            if (box.frame() == null || box.frame().w() <= 0 || box.frame().h() <= 0) return false;
            if (box instanceof SimpleRenderNode parent && (parent.closed() || disabled(parent))) return false;
        }
        return true;
    }

    private static List<SimpleRenderNode> path(SimpleRenderNode leaf) {
        if (!available(leaf)) return List.of();
        var path = new ArrayList<SimpleRenderNode>();
        for (RenderBox box = leaf; box != null; box = box.parent()) {
            if (box instanceof SimpleRenderNode node && !"none".equals(node.values().get("pointer-events"))) {
                path.add(node);
            }
        }
        return path;
    }

    @Override public boolean onInput(GuiInputFrame frame, GuiInputRouter router) {
        if (frame.type() == Type.CANCEL) {
            resetInput();
            return false;
        }
        if (!isActive()) return false;
        control = router.control();
        // 在同一份已发布视图中完成命中、GuiVM 手势投递和 HTML 事件冒泡。
        return inspect(root -> {
            int button = frame.mouseButton();
            var leaf = switch (frame.type()) {
                case MOVE, SCROLL, PRESS, DRAG -> pointer(root, frame);
                case RELEASE, REPEAT -> button >= 0 ? pointer(root, frame) : hover.get();
                default -> hover.get();
            };
            var origin = button >= 0 ? pressed.get(button) : null;
            if (button >= 0 && frame.type() == Type.PRESS) {
                capture(button, leaf);
                focus(leaf);
            } else if (button >= 0 && frame.type() == Type.RELEASE) capture(button, null);
            var hovered = path(leaf);
            List<SimpleRenderNode> focused = button < 0 && !frame.triggerKey().isEmpty() ? path(focus.get()) : List.of();
            return router.dispatch(hovered, focused, input -> switch (input.type()) {
                case PRESS, REPEAT -> {
                    if (button < 0) yield key(hovered, focused, "onkeydown", input);
                    if (!input.isActivation()) yield false;
                    boolean down = bubble(hovered, "onmousedown", input);
                    yield bubble(hovered, "onclick", input) || down;
                }
                case RELEASE, DRAG -> {
                    if (button < 0) yield key(hovered, focused, "onkeyup", input);
                    yield origin != null && bubble(path(origin.get()), input.type() == Type.DRAG ? "ondrag" : "onmouseup", input);
                }
                case MOVE -> bubble(hovered, "onmousemove", input);
                case CHAR -> bubble(path(focus.get()), "onchar", input);
                case SCROLL -> bubble(hovered, "onscroll", input)
                        || scroll.post(leaf == null ? root.childBoxes() : leaf, input.deltaX(), input.deltaY());
                default -> false;
            });
        });
    }

    private static boolean key(List<SimpleRenderNode> hovered, List<SimpleRenderNode> focused,
                               String event, GuiInputFrame input) {
        if (bubble(hovered, event, input)) return true;
        for (var node : focused) {
            if (hovered.contains(node)) break;
            if (invoke(node, event, input)) return true;
        }
        return false;
    }

    private static boolean bubble(List<SimpleRenderNode> nodes, String event, GuiInputFrame input) {
        for (var node : nodes) if (invoke(node, event, input)) return true;
        return false;
    }

    private static boolean invoke(SimpleRenderNode node, String event, GuiInputFrame input) {
        var method = node.events().get(event);
        return method != null && !input.isBound("command_system:html." + event)
                && method.invoke(arguments(event, input));
    }

    /** 键盘模拟点击使用按下时的指针坐标和左键，帧本身保留实际输入。 */
    static Map<String, Object> arguments(String event, GuiInputFrame frame) {
        var fields = frame.arguments();
        if (frame.actionKey().isEmpty()) return fields;
        var args = new LinkedHashMap<>(fields);
        if ("onclick".equals(event)) {
            args.put("x", frame.startX());
            args.put("y", frame.startY());
        }
        args.putIfAbsent("button", 0);
        return Collections.unmodifiableMap(args);
    }

    private SimpleRenderNode pointer(RenderRoot root, GuiInputFrame frame) {
        var next = hit(root, frame.x(), frame.y());
        var before = hover.get();
        if (next != before) {
            hover = new WeakReference<>(next);
            changed(before, next, node -> {
                dirty(node);
                invoke(node, "onmouseleave", frame);
            });
            var entered = new ArrayDeque<SimpleRenderNode>();
            changed(next, before, entered::push);
            for (var node : entered) {
                dirty(node);
                invoke(node, "onmouseenter", frame);
            }
        }
        return next;
    }

    private static boolean disabled(SimpleRenderNode node) {
        return node.states().contains(NodeState.DISABLED) || "true".equals(node.values().get("disabled"))
                || "true".equals(node.attrs().get("disabled")) || "none".equals(node.values().get("display"));
    }

    /** 按绘制顺序保留最后命中的节点。每进入一个内容窗口，把指针换算为相对画布的坐标。 */
    private static SimpleRenderNode hit(RenderRoot entry, double x, double y) {
        var scopes = new ArrayDeque<Scope>();
        scopes.push(new Scope(entry, new Point(x, y)));
        SimpleRenderNode target = null;
        while (!scopes.isEmpty()) {
            var scope = scopes.pop();
            RenderRoot root = scope.root;
            RenderArea seam = root.box().frame();
            if (!scope.pointer.inside(seam)) continue;
            var local = new Point(scope.pointer.x - seam.x(), scope.pointer.y - seam.y()).insideWindow(root.childBoxes());
            if (local == null) continue;
            var hosts = new IdentityHashMap<RenderBox, Point>();
            var pending = new ArrayDeque<Visit>();
            pushCandidates(pending, root.nodes(), local);
            while (!pending.isEmpty()) {
                Visit visit = pending.pop();
                var node = (SimpleRenderNode) visit.node;
                if (disabled(node)) continue;
                if (!"none".equals(node.values().get("pointer-events"))) target = node;
                var child = visit.pointer.insideWindow(node);
                if (child == null) continue;
                if (!node.scopes.isEmpty()) hosts.put(node, child);
                pushCandidates(pending, node.childNodes(), child);
            }
            for (var child : root.rootList().reversed()) {
                var pointer = hosts.get(child.box().parent());
                if (pointer != null) scopes.push(new Scope(child, pointer));
            }
        }
        return target;
    }

    private static void pushCandidates(ArrayDeque<Visit> pending, List<RenderNode> nodes, Point pointer) {
        for (int index = nodes.size() - 1; index >= 0; index--) {
            var node = nodes.get(index);
            if (pointer.inside(node.frame())) pending.push(new Visit(node, pointer));
        }
    }

    private record Scope(RenderRoot root, Point pointer) {}
    private record Visit(RenderNode node, Point pointer) {}
    private record Point(double x, double y) {
        boolean inside(RenderArea area) {
            return area != null && x >= area.x() && x < (long) area.x() + area.w()
                    && y >= area.y() && y < (long) area.y() + area.h();
        }

        Point insideWindow(ChildBoxes box) {
            RenderArea window = box.window();
            if (!inside(window)) return null;
            RenderArea canvas = box.canvas();
            return new Point(x - window.x() - canvas.x(), y - window.y() - canvas.y());
        }
    }
}

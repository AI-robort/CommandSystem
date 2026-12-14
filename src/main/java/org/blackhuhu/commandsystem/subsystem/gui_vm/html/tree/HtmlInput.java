package org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree;

import org.blackhuhu.commandsystem.api.gui_vm.input.GuiKeyInput;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiKeyTarget;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.NodeState;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderNode;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderRoot;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.ChildBoxes;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderBox;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.update.ReloadLevel;

import java.lang.ref.WeakReference;
import java.util.*;
import java.util.function.BiPredicate;
import java.util.function.Consumer;

/** 每个页面独立持有输入状态。命中只读已发布的几何，伪类由下一次样式更新采纳。 */
abstract class HtmlInput implements GuiKeyTarget {
    private final GuiInputSession actions = new GuiInputSession();
    private volatile WeakReference<SimpleRenderNode> hover = new WeakReference<>(null);
    private volatile WeakReference<SimpleRenderNode> focus = new WeakReference<>(null);
    private volatile Map<Integer, WeakReference<SimpleRenderNode>> pressed = Map.of();
    private volatile boolean focused;
    final SimpleScroll scroll = new SimpleScroll();

    abstract void inspect(Consumer<RenderRoot> action);
    abstract void inputError(Throwable error);
    public abstract boolean isActive();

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
        try { actions.migrate(next); }
        catch (RuntimeException failure) { inputError(failure); }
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

    final void clearInput() { clearInput(null); }

    private void clearInput(GuiKeyInput cancellation) {
        try { actions.cancel(cancellation); }
        catch (RuntimeException failure) { inputError(failure); }
        focused = false;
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
        });
    }

    @Override public void setFocused(boolean value) {
        if (!value) clearInput();
        else focused = isActive();
    }

    @Override public boolean isFocused() { return isActive() && focused; }

    @Override public boolean isMouseOver(double x, double y) {
        return dispatch((root, queue) -> hit(root, x, y) != null);
    }

    static boolean available(SimpleRenderNode node) {
        if (node == null || "none".equals(node.values().get("pointer-events"))) return false;
        for (RenderBox box = node; box != null; box = box.parent()) {
            if (box.frame() == null || box.frame().w() <= 0 || box.frame().h() <= 0) return false;
            if (box instanceof SimpleRenderNode parent && (parent.closed() || disabled(parent))) return false;
        }
        return true;
    }

    private static void appendPath(List<SimpleRenderNode> path, SimpleRenderNode leaf) {
        if (!available(leaf)) return;
        for (RenderBox box = leaf; box != null; box = box.parent()) {
            if (box instanceof SimpleRenderNode node && !"none".equals(node.values().get("pointer-events"))) {
                if (path.contains(node)) break;
                path.add(node);
            }
        }
    }

    @Override public boolean onKeyInput(GuiKeyInput input) {
        if (input.type() == GuiKeyInput.Type.CANCEL) {
            clearInput(input);
            return false;
        }
        if (input.type() == GuiKeyInput.Type.TICK && actions.idle()) return false;
        return dispatch((root, queue) -> {
            boolean mouse = input.arguments().containsKey("button");
            int button = mouse ? (int) input.arguments().get("button") : -1;
            boolean pointerEvent = mouse || input.type() == GuiKeyInput.Type.MOVE || input.type() == GuiKeyInput.Type.PRESS;
            var leaf = pointerEvent ? pointer(root, queue, input.x(), input.y()) : hover.get();
            var hoverPath = new ArrayList<SimpleRenderNode>();
            appendPath(hoverPath, leaf);
            var route = new ArrayList<>(hoverPath);
            if (input.type() != GuiKeyInput.Type.TICK) appendPath(route, focus.get());
            var origin = mouse ? pressed.get(button) : null;
            if (mouse && input.type() == GuiKeyInput.Type.PRESS) {
                capture(button, leaf);
                focus(leaf);
                focused = leaf != null;
            }
            if (mouse && input.type() == GuiKeyInput.Type.RELEASE) capture(button, null);
            if (actions.input(input, route, hoverPath)) return true;
            // 已改绑的事件即使没有匹配当前物理键，也不能从原有默认按键再次触发。
            return switch (input.type()) {
                case PRESS, REPEAT -> {
                    if (!mouse) yield fallback(route, "onkeydown", input);
                    boolean down = fallback(route, "onmousedown", input);
                    yield fallback(route, "onclick", input) || down;
                }
                case RELEASE, DRAG -> {
                    if (!mouse) yield fallback(route, "onkeyup", input);
                    if (origin == null) yield false;
                    var captured = new ArrayList<SimpleRenderNode>();
                    appendPath(captured, origin.get());
                    yield fallback(captured, input.type() == GuiKeyInput.Type.DRAG ? "ondrag" : "onmouseup", input);
                }
                case MOVE -> fallback(hoverPath, "onmousemove", input);
                default -> false;
            };
        });
    }

    private static boolean fallback(List<SimpleRenderNode> nodes, String event, GuiKeyInput input) {
        if (input.isBound("command_system:html." + event)) return false;
        for (var node : nodes) {
            var method = node.events().get(event);
            if (method != null && method.invoke(input.arguments())) return true;
        }
        return false;
    }

    @Override public void mouseMoved(double x, double y) {
        dispatch((root, queue) -> queue.bubble(pointer(root, queue, x, y), "onmousemove", x, y));
    }

    @Override public boolean mouseClicked(double x, double y, int button) {
        return dispatch((root, queue) -> {
            var target = pointer(root, queue, x, y);
            capture(button, target);
            focus(target);
            focused = target != null;
            boolean down = queue.bubble(target, "onmousedown", x, y, button);
            return queue.bubble(target, "onclick", x, y, button) || down;
        });
    }

    @Override public boolean mouseReleased(double x, double y, int button) {
        return dispatch((root, queue) -> {
            var target = pointer(root, queue, x, y);
            var origin = pressed.get(button);
            capture(button, null);
            return queue.bubble(origin == null ? target : origin.get(), "onmouseup", x, y, button);
        });
    }

    @Override public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        return dispatch((root, queue) -> {
            pointer(root, queue, x, y);
            var origin = pressed.get(button);
            return origin != null && queue.bubble(origin.get(), "ondrag", x, y, button, dx, dy);
        });
    }

    @Override public boolean mouseScrolled(double x, double y, double scrollX, double scrollY) {
        return dispatch((root, queue) -> {
            var target = pointer(root, queue, x, y);
            return queue.bubble(target, "onscroll", x, y, scrollX, scrollY)
                    || scroll.post(target == null ? root.childBoxes() : target, scrollX, scrollY);
        });
    }

    @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
        return key("onkeydown", key, scanCode, modifiers);
    }

    @Override public boolean keyReleased(int key, int scanCode, int modifiers) {
        return key("onkeyup", key, scanCode, modifiers);
    }

    private boolean key(String event, int key, int scanCode, int modifiers) {
        return dispatch((root, queue) -> queue.bubble(hover.get(), event, key, scanCode, modifiers)
                || queue.bubble(focus.get(), event, key, scanCode, modifiers));
    }

    @Override public boolean charTyped(char character, int modifiers) {
        return dispatch((root, queue) -> queue.bubble(focus.get(), "onchar", String.valueOf(character), modifiers));
    }

    private SimpleRenderNode pointer(RenderRoot root, Queue queue, double x, double y) {
        var next = hit(root, x, y);
        var before = hover.get();
        if (next != before) {
            hover = new WeakReference<>(next);
            changed(before, next, node -> {
                dirty(node);
                queue.add(node, "onmouseleave", x, y);
            });
            var entered = new ArrayDeque<SimpleRenderNode>();
            changed(next, before, entered::push);
            for (var node : entered) {
                dirty(node);
                queue.add(node, "onmouseenter", x, y);
            }
        }
        return next;
    }

    /** 树锁内固定事件目标，离开树锁后才进入 Lua 的执行边界。 */
    private boolean dispatch(BiPredicate<RenderRoot, Queue> action) {
        if (!isActive()) return false;
        Queue queue = new Queue();
        try {
            inspect(root -> queue.handled = action.test(root, queue));
        } catch (RuntimeException error) {
            inputError(error);
        }
        return queue.handled;
    }

    private static final class Queue {
        boolean handled;

        boolean bubble(SimpleRenderNode node, String key, Object... args) {
            // 热更新可能隐藏了先前聚焦或按下的节点。捕获允许拖出窗口，但不能穿过已禁用的祖先。
            if (!available(node)) return false;
            for (RenderBox box = node; box != null; box = box.parent()) {
                if (box instanceof SimpleRenderNode parent && add(parent, key, args)) return true;
            }
            return false;
        }

        boolean add(SimpleRenderNode node, String key, Object... args) {
            if ("none".equals(node.values().get("pointer-events"))) return false;
            var handler = node.events().get(key);
            if (handler == null) return false;
            var info = node.root.registry.registration(key);
            var arguments = new LinkedHashMap<String,Object>();
            if (info != null) for (int i = 0; i < Math.min(args.length, info.params().size()); i++) {
                arguments.put(info.params().get(i), args[i]);
            }
            return handler.invoke(Collections.unmodifiableMap(arguments));
        }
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

package org.blackhuhu.commandsystem.gui_vm;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.Util;
import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.gui_vm.OperationFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.subsystem.DataBase.GestureStorage;
import org.jetbrains.annotations.ApiStatus;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;

/** 原生输入只在所属界面内排队。解析在途时保留原坐标和目标，渲染线程不等待读盘。 */
@ApiStatus.Internal
public final class GuiInput {
    /** 只有最上层提供命中信息。稳定编号可以跨同一页面的排布和局部更新使用。 */
    public interface Targets {
        long hover(int x, int y);
        boolean present(long id);
        boolean accepts(long id, String operation);
    }

    /** 消费状态只在本次同步分发中有效，异步 Lua 不持有帧。 */
    public static final class Frame implements OperationFrame {
        private final String key;
        private final DataObject data;
        private final long target;
        private boolean consumed;

        private Frame(String key, DataObject data, long target) {
            this.key = key;
            this.data = data;
            this.target = target;
        }

        @Override public String getKey() { return key; }
        @Override public DataObject getData() { return data; }
        public long target() { return target; }
        public void consume() { consumed = true; }
    }

    private static final long LONG_MS = 500, DOUBLE_MS = 350;
    private static final int DRAG = 4;
    private final GuiVMImpl gui;
    private final DataObject source;
    private final LinkedHashMap<Lookup, DataHandle> handles = new LinkedHashMap<>(16, .75f, true);
    private final Map<String, Stroke> held = new LinkedHashMap<>();
    private final Map<String, Click> clicks = new HashMap<>();
    private final Set<Stroke> finishing = new HashSet<>();
    private final ArrayDeque<Pending> waiting = new ArrayDeque<>();
    private int x, y;
    private long sequence;

    GuiInput(GuiVMImpl gui, DataObject source) {
        this.gui = gui;
        this.source = source.copy();
    }

    public static GuiInput of(GuiVM gui) {
        return gui instanceof GuiVMImpl vm && vm.valid() ? vm.input : null;
    }

    private record Lookup(String trigger, String kind) {}
    private record Pending(CompletableFuture<?> gate, Runnable send) {}
    private record Binding(String key, DataObject reply, BooleanSupplier dirty) {}
    private record Point(int x, int y, long time) {}
    private record Click(Stroke press, Binding single, Binding twice, Binding release, Point end) {
        void deliver() {
            if (press.live() && !press.send(single, "short", "END", end, 0, 0))
                press.send(release, "release", "END", end, 0, 0);
        }
    }

    private DataHandle handle(String trigger, String kind) {
        // 桥独立置脏。另一个键未命中时不能撤销正在进行的操作。
        var lookup = new Lookup(trigger, kind);
        var handle = handles.computeIfAbsent(lookup, ignored -> ClientManager.getInstance().call(GestureStorage.KEY, source));
        if (handles.size() > 32) handles.pollFirstEntry();
        return handle;
    }

    private final class Stroke {
        final String trigger;
        final int button;
        final long id = ++sequence;
        final Point start = point();
        final long target = hit();
        final List<String> keys;
        final Map<String, CompletableFuture<Binding>> bindings = new HashMap<>();
        Binding active;
        String type;
        boolean cancelled, moved, longTested;
        Point last = start;

        Stroke(String trigger, int button, Set<String> modifiers) {
            this.trigger = trigger;
            this.button = button;
            var all = new LinkedHashSet<>(held.keySet());
            all.addAll(modifiers);
            all.add(trigger);
            keys = List.copyOf(all);
        }

        CompletableFuture<Binding> resolve(String kind) {
            return bindings.computeIfAbsent(kind, name -> {
                var handle = handle(trigger, name);
                var bridge = handle.getBridges().get("resolve");
                if (bridge == null) return CompletableFuture.completedFuture(null);
                var operation = new org.blackhuhu.commandsystem.util.data_object.DataObject(
                        Map.of("trigger", trigger, "type", name, "keys", keys));
                return handle.get("resolve", operation).handle((answer, failure) -> {
                    if (failure != null || answer == null) return null;
                    return answer.get("gesture").map(field ->
                            new Binding(field.toJava(String.class), answer, bridge.getDirtyMark())).orElse(null);
                }).toCompletableFuture();
            });
        }

        boolean live() {
            if (cancelled || !present(target)) return false;
            for (var result : bindings.values()) {
                var binding = result.getNow(null);
                if (binding != null && binding.dirty.getAsBoolean()) return false;
            }
            return true;
        }

        boolean send(Binding binding, String kind, String phase, Point point, double scrollX, double scrollY) {
            if (binding == null || !present(target)) return false;
            var data = binding.reply.copy();
            data.put(Map.of("x", point.x, "y", point.y, "startX", start.x, "startY", start.y,
                    "deltaX", point.x - last.x, "deltaY", point.y - last.y,
                    "scrollX", scrollX, "scrollY", scrollY));
            data.put(Map.of("trigger", trigger, "keys", keys, "button", button, "type", kind,
                    "phase", phase, "duration", point.time - start.time, "operationId", id));
            var frame = new Frame(binding.key, data, target);
            boolean reportsConsumption = gui.top() instanceof Targets;
            gui.operate(frame);
            last = point;
            return frame.consumed || !reportsConsumption;
        }

        void begin(String kind, Point point) {
            var action = resolve(kind).getNow(null);
            if (active == null && live() && send(action, kind, "BEGIN", point, 0, 0)) {
                active = action;
                type = kind;
            }
        }

        void end(Point point, boolean cancel) {
            var operation = active;
            active = null;
            if (cancel) cancelled = true;
            if (operation != null) send(operation, type, cancel ? "CANCEL" : "END", point, 0, 0);
        }
    }

    private long hit() { return gui.top() instanceof Targets tree ? tree.hover(x, y) : -1; }
    private boolean present(long id) { return !(gui.top() instanceof Targets tree) || tree.present(id); }
    private Point point() { return new Point(x, y, Util.getMillis()); }

    private void enqueue(CompletableFuture<?> task, Runnable action) {
        waiting.addLast(new Pending(task, action));
        drain();
    }

    private void drain() {
        while (!waiting.isEmpty() && waiting.getFirst().gate.isDone()) waiting.removeFirst().send.run();
    }

    public boolean down(String key, int button, int x, int y, Set<String> modifiers) {
        position(x, y);
        if (held.containsKey(key)) return true;
        // 重新调用同一个桥会置净其标记，必须先丢弃改绑前仍在等双击的点击。
        var old = clicks.get(key);
        if (old != null && !old.press.live()) clicks.remove(key);
        var press = new Stroke(key, button, modifiers);
        held.put(key, press);
        if (press.target == 0) return false;
        press.resolve("short");
        enqueue(press.resolve("press"), () -> press.begin("press", press.start));
        return true;
    }

    public boolean up(String key, int x, int y) {
        position(x, y);
        var press = held.remove(key);
        if (press == null || press.target == 0) return false;
        var end = point();
        long atRelease = hit();
        if (press.button >= 0 && Math.hypot(x - press.start.x, y - press.start.y) >= DRAG) press.moved = true;
        checkLong(press, end);
        if (press.active != null && waiting.isEmpty()) {
            press.end(end, !press.live());
            return true;
        }
        finishing.add(press);
        var single = press.resolve("short");
        var twice = press.resolve("double");
        var release = press.resolve("release");
        enqueue(CompletableFuture.allOf(single, twice, release), () -> {
            finishing.remove(press);
            if (!press.live()) { press.end(end, true); return; }
            if (press.active != null) { press.end(end, false); return; }
            if (press.moved || press.target != atRelease) return;
            var click = single.getNow(null);
            var second = twice.getNow(null);
            if (second != null && gui.top() instanceof Targets tree && !tree.accepts(press.target, second.key))
                second = null;
            if (second != null) {
                var first = clicks.remove(key);
                if (first != null && first.press.live()) {
                    if (first.press.target == press.target && first.press.keys.equals(press.keys)
                            && first.twice.key.equals(second.key)
                            && end.time - first.end.time <= DOUBLE_MS) {
                        press.send(second, "double", "END", end, 0, 0);
                        return;
                    }
                    first.deliver();
                }
                clicks.put(key, new Click(press, click, second, release.getNow(null), end));
            } else if (!press.send(click, "short", "END", end, 0, 0)) {
                press.send(release.getNow(null), "release", "END", end, 0, 0);
            }
        });
        return true;
    }

    public boolean drag(int button, int x, int y) {
        position(x, y);
        var press = held.get(InputConstants.Type.MOUSE.getOrCreate(button).getName());
        if (press == null || press.target == 0) return false;
        var now = point();
        if (!press.moved && Math.hypot(x - press.start.x, y - press.start.y) < DRAG) return false;
        press.moved = true;
        enqueue(press.resolve("drag"), () -> {
            if (!press.live()) { press.end(now, true); return; }
            if (press.active == null) press.begin("drag", now);
            else press.send(press.active, press.type, "UPDATE", now, 0, 0);
        });
        return true;
    }

    public boolean wheel(int x, int y, double dx, double dy, Set<String> modifiers) {
        position(x, y);
        var wheel = new Stroke("Wheel", -1, modifiers);
        if (wheel.target == 0) return false;
        var action = wheel.resolve("scroll");
        enqueue(action, () -> {
            if (wheel.live()) wheel.send(action.getNow(null), "scroll", "END", wheel.start, dx, dy);
        });
        return true;
    }

    private void checkLong(Stroke press, Point now) {
        if (press.longTested || press.moved || press.active != null || now.time - press.start.time < LONG_MS) return;
        press.longTested = true;
        enqueue(press.resolve("long"), () -> press.begin("long", now));
    }

    public void position(int x, int y) { this.x = x; this.y = y; }
    public int x() { return x; }
    public int y() { return y; }

    void advance(int x, int y) {
        position(x, y);
        drain();
        if (held.isEmpty() && clicks.isEmpty()) return;
        var now = point();
        for (var press : new ArrayList<>(held.values())) {
            if (press.target == 0 || press.cancelled) continue;
            if (!press.live()) press.end(now, true);
            else checkLong(press, now);
        }
        for (var click : new ArrayList<>(clicks.values())) {
            if (now.time - click.end.time < DOUBLE_MS) continue;
            clicks.remove(click.press.trigger);
            click.deliver();
        }
    }

    /** 窗口离开前台即清空未确认输入。下次打开不能接收旧的释放或异步结果。 */
    public void cancel() {
        if (held.isEmpty() && finishing.isEmpty() && clicks.isEmpty() && waiting.isEmpty()) return;
        waiting.clear();
        clicks.clear();
        var heldBefore = new ArrayList<>(held.values());
        heldBefore.addAll(finishing);
        held.clear();
        finishing.clear();
        for (var press : heldBefore) press.end(point(), true);
    }

    void close() {
        cancel();
        handles.clear();
    }
}

package org.blackhuhu.commandsystem.subsystem.gui_vm.input;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import org.blackhuhu.commandsystem.api.gui_vm.RenderLayer;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiActionHandler;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiInputFrame.Type;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiInputRouter;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiKeyTarget;

import java.util.*;
import java.util.function.UnaryOperator;

/** 每个 GuiVM 一个输入会话。即使没有绑定表，层也只接收打包后的输入帧。 */
public final class GuiKeys {
    private KeyBindings bindings;
    private final GuiInputSession actions = new GuiInputSession();
    private final Map<String, GuiFrameSnapshot.Start> pressed = new LinkedHashMap<>();
    private final Set<String> cancelled = new HashSet<>();
    private Activation active;
    private long sequence;
    private boolean windowActive, pointerKnown, closed;
    private double x, y;

    public GuiKeys(KeyBindings bindings) { this.bindings = bindings; }

    /** 层只能在自己的激活期内迁移或撤回目标，上一轮的回调不会改到新层。 */
    private final class Activation implements GuiInputRouter.Control {
        final RenderLayer layer;
        Activation(RenderLayer layer) { this.layer = layer; }

        @Override public void remap(UnaryOperator<GuiKeyTarget> replacement) {
            if (active == this) actions.migrate(replacement);
        }

        @Override public void cancel() {
            if (active == this) GuiKeys.this.cancel();
        }
    }

    /** 在层持有本次命中视图时完成行为选择、投递和默认处理。 */
    private final class Delivery implements GuiInputRouter {
        private final Activation owner;
        private final GuiFrameSnapshot frame;
        private boolean available = true;

        Delivery(Activation owner, GuiFrameSnapshot frame) {
            this.owner = owner;
            this.frame = frame;
        }

        boolean send() {
            try { return owner.layer.onInput(frame, this); }
            finally { available = false; }
        }

        @Override public Control control() { return owner; }

        @Override public boolean dispatch(List<? extends GuiKeyTarget> pointer, List<? extends GuiKeyTarget> focus,
                                          GuiActionHandler defaults) {
            if (!available) throw new IllegalStateException("输入帧已投递或已过期");
            available = false;
            if (active != owner) return false;
            if (actions.input(frame, pointer, focus)) return true;
            return active == owner && frame.type() != Type.TICK && defaults.handle(frame);
        }
    }

    private boolean select(RenderLayer layer) {
        if (active != null && active.layer != layer) cancel();
        // 旧层的 CANCEL 回调可以同步关闭整个 GuiVM，此时不能激活已被释放的下层。
        if (closed || layer == null) return false;
        if (active == null) active = new Activation(layer);
        return true;
    }

    public void rebind(KeyBindings next) {
        cancel();
        bindings = next;
    }

    public void close() {
        closed = true;
        cancel();
    }

    public void cancel() {
        var previous = active;
        if (previous == null) return;
        active = null;
        cancelled.addAll(pressed.keySet());
        pressed.clear();
        pointerKnown = false;
        var frame = sample(Type.CANCEL, "", 0, 0, Map.of());
        try { actions.cancel(frame); }
        finally { new Delivery(previous, frame).send(); }
    }

    public void tick(RenderLayer layer, int mouseX, int mouseY) {
        var game = Minecraft.getInstance();
        boolean focused = game == null || game.isWindowActive();
        if (windowActive && !focused) cancel();
        windowActive = focused;
        if (!select(layer)) return;
        if (!pointerKnown) {
            x = mouseX;
            y = mouseY;
        }
        if (!actions.idle()) send(Type.TICK, "", 0, 0, Map.of());
    }

    private GuiFrameSnapshot sample(Type type, String key, double dx, double dy, Map<String, Object> args) {
        long now = System.nanoTime();
        var origin = type == Type.RELEASE ? pressed.remove(key) : pressed.get(key);
        if (type == Type.PRESS && origin != null) type = Type.REPEAT;
        Set<String> keys;
        if (type == Type.PRESS) {
            var down = new HashSet<>(pressed.keySet());
            down.add(key);
            keys = Set.copyOf(down);
        } else keys = Set.copyOf(pressed.keySet());
        if (origin == null) {
            origin = new GuiFrameSnapshot.Start(++sequence, now, key, x, y, keys,
                    type == Type.PRESS ? bindings.match(key, keys) : Collections.emptyNavigableMap(), bindings);
            if (type == Type.PRESS) pressed.put(key, origin);
        }
        return GuiFrameSnapshot.input(type, now, origin, keys, x, y, dx, dy, args);
    }

    private boolean send(Type type, String physical, double dx, double dy, Map<String, Object> args) {
        if (type == Type.PRESS) cancelled.remove(physical);
        if (cancelled.contains(physical)) {
            if (type == Type.RELEASE) cancelled.remove(physical);
            return true;
        }
        if ((type == Type.RELEASE || type == Type.DRAG) && !pressed.containsKey(physical)) return false;
        return new Delivery(active, sample(type, physical, dx, dy, args)).send();
    }

    public boolean keyboard(RenderLayer layer, Type type, int key, int scan, int modifiers) {
        if (!select(layer)) return false;
        return send(type, InputConstants.getKey(key, scan).getName(), 0, 0,
                Map.of("key", key, "scanCode", scan, "modifiers", modifiers));
    }

    public boolean character(RenderLayer layer, char character, int modifiers) {
        return select(layer) && send(Type.CHAR, "", 0, 0,
                Map.of("character", String.valueOf(character), "modifiers", modifiers));
    }

    public boolean mouse(RenderLayer layer, Type type, double x, double y, int button, double dx, double dy) {
        if (!select(layer)) return false;
        if (type == Type.MOVE && pointerKnown) {
            dx = x - this.x;
            dy = y - this.y;
        }
        pointerKnown = true;
        this.x = x;
        this.y = y;
        String physical = button < 0 ? "" : InputConstants.Type.MOUSE.getOrCreate(button).getName();
        return send(type, physical, dx, dy, button < 0 ? Map.of() : Map.of("button", button));
    }
}

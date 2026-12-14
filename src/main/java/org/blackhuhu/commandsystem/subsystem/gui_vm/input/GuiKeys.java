package org.blackhuhu.commandsystem.subsystem.gui_vm.input;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import org.blackhuhu.commandsystem.api.gui_vm.RenderLayer;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiKeyInput;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiKeyInput.Binding;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiKeyInput.Type;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiKeyTarget;

import java.util.*;

/** 每个 GuiVM 自己保留按下现场。已匹配的动作不能随着重复输入和修饰键变化被重新选入。 */
public final class GuiKeys {
    private static final SequencedMap<String, Binding> NONE = Collections.emptyNavigableMap();
    private record Sample(Type type, String key, long timeNanos, double x, double y, Set<String> downKeys,
                          SequencedMap<String, Binding> candidates, KeyBindings bindings,
                          Map<String, Object> arguments) implements GuiKeyInput {
        @Override public boolean isDown(String name) { return KeyBindings.isDown(downKeys, name); }
        @Override public boolean isBound(String action) { return bindings.contains(action); }
    }

    private final KeyBindings bindings;
    private final Map<String, SequencedMap<String, Binding>> pressed = new LinkedHashMap<>();
    // 切换输入层时旧按键的拖动与松开不得落在新层，包括仍走原始回调的渲染层。
    private final Set<String> cancelled = new HashSet<>();
    private GuiKeyTarget target;
    private boolean windowActive, pointerKnown;
    private double x, y;

    public GuiKeys(KeyBindings bindings) { this.bindings = bindings; }

    public boolean select(RenderLayer active) {
        var next = active instanceof GuiKeyTarget keyed ? keyed : null;
        if (target != next) {
            cancelled.addAll(pressed.keySet());
            cancel();
            target = next;
        }
        return target != null;
    }

    public void cancel() {
        var previous = target;
        target = null;
        pointerKnown = false;
        pressed.clear();
        if (previous != null) previous.onKeyInput(sample(Type.CANCEL, "", NONE, Map.of()));
    }

    public void tick(int mouseX, int mouseY) {
        var game = Minecraft.getInstance();
        boolean active = game == null || game.isWindowActive();
        if (windowActive && !active) cancel();
        windowActive = active;
        if (target == null) return;
        if (!pointerKnown) {
            x = mouseX;
            y = mouseY;
        }
        target.onKeyInput(sample(Type.TICK, "", NONE, Map.of()));
    }

    private Sample sample(Type type, String key, SequencedMap<String, Binding> candidates, Map<String, Object> args) {
        return new Sample(type, key, System.nanoTime(), x, y, Set.copyOf(pressed.keySet()), candidates, bindings, args);
    }

    private boolean send(Type type, String key, Map<String, Object> args) {
        SequencedMap<String, Binding> candidates;
        if (type == Type.PRESS) {
            if (pressed.containsKey(key)) type = Type.REPEAT;
            candidates = pressed.get(key);
            if (candidates == null) {
                pressed.put(key, NONE);
                candidates = bindings.match(key, pressed.keySet());
                pressed.put(key, candidates);
            }
        } else {
            candidates = type == Type.RELEASE ? pressed.remove(key) : pressed.get(key);
            if (candidates == null) return false;
        }
        return target.onKeyInput(sample(type, key, candidates, args));
    }

    private boolean stale(String physical, Type type) {
        if (type == Type.PRESS) cancelled.remove(physical);
        return type == Type.RELEASE ? cancelled.remove(physical) : cancelled.contains(physical);
    }

    public boolean keyboard(RenderLayer layer, Type type, int key, int scan, int modifiers) {
        select(layer);
        var physical = InputConstants.getKey(key, scan).getName();
        if (stale(physical, type)) return true;
        if (target == null) return layer != null && (type == Type.PRESS
                ? layer.keyPressed(key, scan, modifiers) : layer.keyReleased(key, scan, modifiers));
        return send(type, physical, Map.of("key", key, "scanCode", scan, "modifiers", modifiers));
    }

    public void move(double x, double y) {
        pointerKnown = true;
        this.x = x;
        this.y = y;
        target.onKeyInput(sample(Type.MOVE, "", NONE, Map.of("x", x, "y", y)));
    }

    public boolean mouse(RenderLayer layer, Type type, double x, double y, int button, double dx, double dy) {
        select(layer);
        var physical = InputConstants.Type.MOUSE.getOrCreate(button).getName();
        if (stale(physical, type)) return true;
        if (target == null) return layer != null && switch (type) {
            case PRESS -> layer.mouseClicked(x, y, button);
            case RELEASE -> layer.mouseReleased(x, y, button);
            case DRAG -> layer.mouseDragged(x, y, button, dx, dy);
            default -> false;
        };
        pointerKnown = true;
        this.x = x;
        this.y = y;
        return send(type, physical,
                Map.of("x", x, "y", y, "button", button, "dx", dx, "dy", dy));
    }
}

package org.blackhuhu.commandsystem.subsystem.gui_vm.input;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.resources.ResourceLocation;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiInputFrame.Gesture;

import java.util.*;

/** 打开时编译一次。按触发键索引，按文件顺序保留所有候选。 */
public final class KeyBindings {
    record Binding(Gesture gesture, Map<String, Boolean> conditions) {}
    private static final Set<String> GESTURES = Set.of("press", "release", "short", "long", "double", "drag");
    private final Map<String, LinkedHashMap<String, Binding>> byKey = new HashMap<>();
    private final Set<String> actions;

    private KeyBindings(Map<String, DataValue> table, DataObject values) {
        actions = Set.copyOf(table.keySet());
        for (var entry : table.entrySet()) {
            String action = entry.getKey();
            int index = -1;
            try {
                var location = ResourceLocation.tryParse(action);
                if (location == null || location.getPath().isEmpty() || !action.equals(location.toString()))
                    throw new IllegalArgumentException("需要完整的行为键 namespace:path");
                var used = new HashSet<String>();
                var conditions = new LinkedHashMap<String, Boolean>();
                String trigger = null, gesture = null;
                for (var item : values.with("row", entry.getValue()).getList("row")) {
                    index++;
                    var pair = values.with("row", item).getObject("row");
                    if (!pair.values().keySet().equals(Set.of("key", "state")))
                        throw new IllegalArgumentException("每项只允许 key 和 state");
                    String key = normalize(pair.getString("key"));
                    if (!used.add(key)) throw new IllegalArgumentException("按键重复 " + key);
                    String state = pair.getString("state");
                    if ("down".equals(state) || "up".equals(state)) conditions.put(key, "down".equals(state));
                    else {
                        if (!GESTURES.contains(state)) throw new IllegalArgumentException("未知 state " + state);
                        if (trigger != null) throw new IllegalArgumentException("多个触发键");
                        trigger = key;
                        gesture = state;
                    }
                }
                if (trigger == null) throw new IllegalArgumentException("缺少触发键");
                var binding = new Binding(Gesture.valueOf(gesture.toUpperCase(Locale.ROOT)), Map.copyOf(conditions));
                for (String physical : physicalKeys(trigger))
                    byKey.computeIfAbsent(physical, k -> new LinkedHashMap<>()).put(action, binding);
            } catch (RuntimeException invalid) {
                throw new IllegalArgumentException("keybindings.json " + action + (index < 0 ? "" : "[" + index + "]")
                        + " " + invalid.getMessage(), invalid);
            }
        }
    }

    public static KeyBindings from(DataObject data) {
        if (!data.values().containsKey(GuiVM.KEYBINDINGS)) return new KeyBindings(Map.of(), data);
        return new KeyBindings(data.getObject(GuiVM.KEYBINDINGS).values(), data.without(GuiVM.KEYBINDINGS));
    }

    boolean contains(String action) { return actions.contains(action); }

    SequencedMap<String, Binding> match(String key, Set<String> down) {
        var bindings = byKey.get(key);
        if (bindings == null) return Collections.emptyNavigableMap();
        var candidates = new LinkedHashMap<String, Binding>();
        bindings.forEach((action, binding) -> {
            for (var condition : binding.conditions().entrySet())
                if (held(down, condition.getKey()) != condition.getValue()) return;
            candidates.put(action, binding);
        });
        return Collections.unmodifiableSequencedMap(candidates);
    }

    public static boolean isDown(Set<String> down, String key) {
        return held(down, normalize(key));
    }

    private static boolean held(Set<String> down, String key) {
        for (String physical : physicalKeys(key)) if (down.contains(physical)) return true;
        return false;
    }

    private static List<String> physicalKeys(String key) {
        return switch (key) {
            case "shift" -> List.of("key.keyboard.left.shift", "key.keyboard.right.shift");
            case "ctrl" -> List.of("key.keyboard.left.control", "key.keyboard.right.control");
            case "alt" -> List.of("key.keyboard.left.alt", "key.keyboard.right.alt");
            case "super" -> List.of("key.keyboard.left.win", "key.keyboard.right.win");
            default -> List.of(key);
        };
    }

    private static String normalize(String key) {
        String name = key.trim().toLowerCase(Locale.ROOT);
        return switch (name) {
            case "shift", "alt" -> name;
            case "control", "ctrl" -> "ctrl";
            case "super", "meta", "win" -> "super";
            case "mouseleft" -> "key.mouse.left";
            case "mouseright" -> "key.mouse.right";
            case "mousemiddle" -> "key.mouse.middle";
            default -> {
                String physical = name.startsWith("key.") || name.startsWith("scancode.") ? name : "key.keyboard." + name;
                try {
                    var input = InputConstants.getKey(physical);
                    if (input.getValue() < 0) throw new IllegalArgumentException();
                    yield input.getName();
                } catch (RuntimeException invalid) {
                    throw new IllegalArgumentException("未知物理键 " + key, invalid);
                }
            }
        };
    }
}

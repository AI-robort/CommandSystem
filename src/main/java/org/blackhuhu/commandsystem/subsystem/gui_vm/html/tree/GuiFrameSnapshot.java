package org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree;

import org.blackhuhu.commandsystem.api.sub_system.html.input.GuiInputFrame;
import org.blackhuhu.commandsystem.subsystem.gui_vm.input.KeyBindings;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

record GuiFrameSnapshot(long id, String actionKey, Set<String> candidateActionKeys, Gesture gesture, Phase phase, String triggerKey,
                        Set<String> startDownKeys, Set<String> downKeys, long elapsedNanos,
                        double startX, double startY, double x, double y, double deltaX, double deltaY,
                        Map<String, Object> physicalArgs, boolean continuing) implements GuiInputFrame {
    GuiFrameSnapshot {
        candidateActionKeys = Collections.unmodifiableSet(new LinkedHashSet<>(candidateActionKeys));
    }

    @Override public boolean isActivation() {
        if (actionKey.isEmpty() || continuing) return false;
        return phase == Phase.BEGIN || phase == Phase.END && switch (gesture) {
            case SHORT, DOUBLE, RELEASE -> true;
            default -> false;
        };
    }

    @Override public boolean isDown(String key) { return KeyBindings.isDown(downKeys, key); }

    @Override public Map<String, Object> arguments() {
        Map<String, Object> args = new LinkedHashMap<>(physicalArgs);
        boolean click = actionKey.equals("command_system:html.onclick");
        args.put("x", click ? startX : x);
        args.put("y", click ? startY : y);
        args.putIfAbsent("button", 0);
        args.put("dx", deltaX);
        args.put("dy", deltaY);
        args.put("dragX", deltaX);
        args.put("dragY", deltaY);
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("id", id);
        input.put("actionKey", actionKey);
        input.put("candidateActionKeys", List.copyOf(candidateActionKeys));
        input.put("gesture", gesture.name().toLowerCase(java.util.Locale.ROOT));
        input.put("phase", phase.name().toLowerCase(java.util.Locale.ROOT));
        input.put("triggerKey", triggerKey);
        input.put("startDownKeys", List.copyOf(startDownKeys));
        input.put("downKeys", List.copyOf(downKeys));
        input.put("elapsedNanos", elapsedNanos);
        input.put("startX", startX);
        input.put("startY", startY);
        input.put("x", x);
        input.put("y", y);
        input.put("deltaX", deltaX);
        input.put("deltaY", deltaY);
        input.put("isActivation", isActivation());
        args.put("input", Map.copyOf(input));
        return Collections.unmodifiableMap(args);
    }

    /** Lua 事件可跨输入周期保留字段。对组件交来的可变表和列表在按下时取值。 */
    static Object snapshot(Object value, int depth) {
        if (value == null || value instanceof Boolean || value instanceof String || value instanceof Byte
                || value instanceof Short || value instanceof Integer || value instanceof Long
                || value instanceof Double || value instanceof Float) return value;
        if (depth >= 32) throw new IllegalArgumentException("按键数据嵌套过深或包含循环");
        if (value instanceof Map<?, ?> map) {
            Map<Object, Object> copy = new LinkedHashMap<>();
            map.forEach((key, item) -> copy.put(snapshot(key, depth + 1), snapshot(item, depth + 1)));
            return Collections.unmodifiableMap(copy);
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>(list.size());
            for (Object item : list) copy.add(snapshot(item, depth + 1));
            return Collections.unmodifiableList(copy);
        }
        throw new IllegalArgumentException("按键数据不支持 " + value.getClass().getName());
    }
}

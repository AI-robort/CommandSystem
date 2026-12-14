package org.blackhuhu.commandsystem.subsystem.gui_vm.input;

import org.blackhuhu.commandsystem.api.gui_vm.input.GuiInputFrame;

import java.util.*;

/** 一个操作只保存一份按下快照。默认输入和已确认行为都使用同一种只读帧。 */
record GuiFrameSnapshot(Type type, long timeNanos, Start origin, String actionKey, Gesture gesture, Phase phase,
                        Set<String> downKeys, double x, double y, double deltaX, double deltaY,
                        Map<String, Object> physicalArgs, boolean continuing) implements GuiInputFrame {
    record Start(long id, long timeNanos, String key, double x, double y, Set<String> down,
                 SequencedMap<String, KeyBindings.Binding> candidates, KeyBindings bindings) {}

    static GuiFrameSnapshot input(Type type, long now, Start origin, Set<String> down, double x, double y,
                                  double dx, double dy, Map<String, Object> args) {
        Phase phase = switch (type) {
            case PRESS -> Phase.BEGIN;
            case RELEASE, CHAR, SCROLL -> Phase.END;
            case DRAG, MOVE, REPEAT, TICK -> Phase.UPDATE;
            case CANCEL -> Phase.CANCEL;
        };
        return new GuiFrameSnapshot(type, now, origin, "", Gesture.DEFAULT, phase, down, x, y, dx, dy, args, false);
    }

    GuiFrameSnapshot action(Start origin, String action, Gesture kind, Phase phase, double dx, double dy,
                            Map<String, Object> fields, boolean continuing) {
        return new GuiFrameSnapshot(type, timeNanos, origin, action, kind, phase, downKeys, x, y, dx, dy, fields, continuing);
    }

    @Override public long id() { return origin.id(); }
    @Override public String triggerKey() { return origin.key(); }
    @Override public int mouseButton() { return (int) physicalArgs.getOrDefault("button", -1); }
    @Override public Set<String> startDownKeys() { return origin.down(); }
    @Override public double startX() { return origin.x(); }
    @Override public double startY() { return origin.y(); }
    @Override public long elapsedNanos() { return Math.max(0, timeNanos - origin.timeNanos()); }
    @Override public Set<String> candidateActionKeys() { return origin.candidates().sequencedKeySet(); }
    @Override public boolean isBound(String action) { return origin.bindings().contains(action); }
    @Override public boolean isDown(String key) { return KeyBindings.isDown(downKeys, key); }

    @Override public boolean isActivation() {
        if (continuing) return false;
        if (gesture == Gesture.DEFAULT) return type == Type.PRESS || type == Type.CHAR || type == Type.SCROLL;
        return phase == Phase.BEGIN || phase == Phase.END && switch (gesture) {
            case SHORT, DOUBLE, RELEASE -> true;
            default -> false;
        };
    }

    @Override public Map<String, Object> arguments() {
        Map<String, Object> args = new LinkedHashMap<>(physicalArgs);
        args.put("x", x);
        args.put("y", y);
        args.put("dx", deltaX);
        args.put("dy", deltaY);
        args.put("dragX", deltaX);
        args.put("dragY", deltaY);
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("id", id());
        input.put("type", type.name().toLowerCase(Locale.ROOT));
        input.put("actionKey", actionKey);
        input.put("candidateActionKeys", List.copyOf(candidateActionKeys()));
        input.put("gesture", gesture.name().toLowerCase(Locale.ROOT));
        input.put("phase", phase.name().toLowerCase(Locale.ROOT));
        input.put("triggerKey", triggerKey());
        input.put("startDownKeys", List.copyOf(startDownKeys()));
        input.put("downKeys", List.copyOf(downKeys));
        input.put("elapsedNanos", elapsedNanos());
        input.put("startX", startX());
        input.put("startY", startY());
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

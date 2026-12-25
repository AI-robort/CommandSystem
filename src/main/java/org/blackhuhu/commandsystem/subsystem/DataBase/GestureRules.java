package org.blackhuhu.commandsystem.subsystem.DataBase;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 一份独立的键映射。只比较本次输入，不持有按下历史、账号或界面。 */
final class GestureRules {
    private static final Set<String> RULE = Set.of("trigger", "type", "down", "up", "gesture");
    private static final Set<String> INPUT = Set.of("keys", "trigger", "type");
    private static final Set<String> MODIFIERS = Set.of("ctrl", "shift", "alt", "super");

    private record Trigger(String key, String type) {}
    private record Rule(Set<String> down, Set<String> up, String gesture) {
        int specificity() { return down.size() + up.size(); }
        boolean matches(Set<String> held) {
            for (var key : down) if (!pressed(held, key)) return false;
            for (var key : up) if (pressed(held, key)) return false;
            return true;
        }
    }

    record Input(Set<String> keys, String trigger, String type) {
        static Input parse(DataObject input) {
            if (input == null || !INPUT.containsAll(input.values().keySet()))
                throw new IllegalArgumentException("无效的操作输入");
            var keys = new HashSet<>(GestureRules.keys(input, "keys"));
            String trigger = input.get("trigger").isPresent() ? key(text(input, "trigger")) : null;
            if (trigger != null) keys.add(trigger);
            if (keys.isEmpty()) throw new IllegalArgumentException("缺少触发键");
            if (trigger == null) {
                if (keys.size() == 1) trigger = keys.iterator().next();
                else for (var candidate : keys) {
                    if (MODIFIERS.contains(group(candidate))) continue;
                    if (trigger != null) { trigger = null; break; }
                    trigger = candidate;
                }
            }
            return new Input(Set.copyOf(keys), trigger, GestureRules.type(input));
        }
    }

    private final Map<Trigger, List<Rule>> byTrigger;
    private final Map<Set<String>, String> combinations;

    GestureRules(DataObject document) {
        var rules = new HashMap<Trigger, List<Rule>>();
        var exact = new HashMap<Set<String>, String>();
        if (document.get("bindings").isPresent()) {
            if (document.values().size() != 1 || !(raw(document, "bindings") instanceof List<?> entries))
                throw new IllegalArgumentException("bindings 必须是规则列表");
            for (Object item : entries) {
                if (!(value(item) instanceof DataObject entry) || !RULE.containsAll(entry.values().keySet()))
                    throw new IllegalArgumentException("无效的手势声明");
                String trigger = key(text(entry, "trigger"));
                var down = keys(entry, "down");
                var up = keys(entry, "up");
                for (var name : down) {
                    if (up.contains(name) || up.contains(group(name)) || MODIFIERS.contains(name)
                            && up.contains("left." + name) && up.contains("right." + name))
                        throw new IllegalArgumentException("同一个键不能既要求按下又要求松开");
                }
                if (pressed(down, trigger) || pressed(up, trigger) || down.contains(group(trigger)) || up.contains(group(trigger)))
                    throw new IllegalArgumentException("触发键不能同时作为条件");
                String type = type(entry);
                var rule = new Rule(down, up, gesture(text(entry, "gesture")));
                rules.computeIfAbsent(new Trigger(trigger, type), ignored -> new ArrayList<>()).add(rule);
                // 左右修饰键的专用条件和通用条件参加同一次排序，不能互相遮掉可用候选。
                if (MODIFIERS.contains(trigger)) {
                    rules.computeIfAbsent(new Trigger("left." + trigger, type), ignored -> new ArrayList<>()).add(rule);
                    rules.computeIfAbsent(new Trigger("right." + trigger, type), ignored -> new ArrayList<>()).add(rule);
                }
            }
            // List.sort 为稳定排序。条件数相同的规则沿用文件顺序。
            rules.replaceAll((trigger, options) -> {
                options.sort(Comparator.comparingInt(Rule::specificity).reversed());
                return List.copyOf(options);
            });
        } else {
            // 原组合键表使用完整按键集合精确匹配，顺序和物理键大小写不影响结果。
            document.values().forEach((combo, field) -> {
                if (exact.putIfAbsent(split(combo), gesture(text(document, combo))) != null)
                    throw new IllegalArgumentException("重复的组合键 " + combo);
            });
        }
        byTrigger = Map.copyOf(rules);
        combinations = Map.copyOf(exact);
    }

    String resolve(Input input) {
        if (!combinations.isEmpty()) {
            // 简写没有声明持续阶段。一次组合只在短按确认或独立滚轮输入时交付一次。
            if (!input.type.equals("short") && !input.type.equals("scroll")) return null;
            String exact = combinations.get(input.keys);
            if (exact != null) return exact;
            var generic = new HashSet<String>();
            for (String key : input.keys) generic.add(group(key));
            return combinations.get(generic);
        }
        if (input.trigger == null) throw new IllegalArgumentException("多个主键必须指定 trigger");
        var options = byTrigger.get(new Trigger(input.trigger, input.type));
        if (options != null) for (var rule : options) if (rule.matches(input.keys)) return rule.gesture;
        return null;
    }

    private static String type(DataObject data) {
        return data.get("type").isEmpty() ? "short" : text(data, "type").strip().toLowerCase(Locale.ROOT);
    }

    private static String gesture(String name) {
        if (!name.equals(name.strip())) throw new IllegalArgumentException("操作键不能有首尾空白");
        return name;
    }

    private static Object value(Object object) {
        if (!(object instanceof ValueContainer field)) return object;
        return field.current().isNull() ? null : field.toJava(Object.class);
    }

    private static Object raw(DataObject data, String name) {
        return value(data.get(name).orElse(null));
    }

    private static String text(DataObject data, String name) {
        if (raw(data, name) instanceof String s && !s.isBlank() && s.indexOf('\0') < 0) return s;
        throw new IllegalArgumentException("需要非空字符串 " + name);
    }

    private static Set<String> keys(DataObject data, String name) {
        if (data.get(name).isEmpty()) return Set.of();
        Object raw = raw(data, name);
        if (raw instanceof String combination) return split(combination);
        if (!(raw instanceof List<?> list)) throw new IllegalArgumentException("需要组合键或键列表");
        var keys = new HashSet<String>();
        for (var item : list) {
            if (!(value(item) instanceof String s)) throw new IllegalArgumentException("键必须是字符串");
            keys.add(key(s));
        }
        return Set.copyOf(keys);
    }

    private static Set<String> split(String combo) {
        var set = new HashSet<String>();
        for (String part : combo.split("\\+", -1)) set.add(key(part));
        return Set.copyOf(set);
    }

    private static String key(String raw) {
        String name = raw.strip().toLowerCase(Locale.ROOT);
        if (name.startsWith("key.keyboard.")) name = name.substring("key.keyboard.".length());
        if (name.isBlank() || name.indexOf('+') >= 0 || name.indexOf('\0') >= 0)
            throw new IllegalArgumentException("无效的键");
        return switch (name) {
            case "key.mouse.left", "mouse.left" -> "mouseleft";
            case "key.mouse.right", "mouse.right" -> "mouseright";
            case "key.mouse.middle", "mouse.middle" -> "mousemiddle";
            case "control" -> "ctrl";
            case "meta", "win" -> "super";
            case "left.control", "leftctrl" -> "left.ctrl";
            case "right.control", "rightctrl" -> "right.ctrl";
            case "leftshift" -> "left.shift";
            case "rightshift" -> "right.shift";
            case "leftalt" -> "left.alt";
            case "rightalt" -> "right.alt";
            case "left.win", "leftsuper" -> "left.super";
            case "right.win", "rightsuper" -> "right.super";
            default -> name;
        };
    }

    private static String group(String name) {
        if (name.startsWith("left.") || name.startsWith("right.")) {
            String group = name.substring(name.indexOf('.') + 1);
            if (MODIFIERS.contains(group)) return group;
        }
        return name;
    }

    private static boolean pressed(Set<String> keys, String key) {
        return keys.contains(key) || MODIFIERS.contains(key)
                && (keys.contains("left." + key) || keys.contains("right." + key));
    }
}

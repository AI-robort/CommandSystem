package org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.sub_system.html.register.HtmlRegister;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.css.SimpleCssParser;
import org.blackhuhu.commandsystem.util.data_object.DataObjectContents;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 基础绑定只读取字段路径和从 1 起算的数组下标，不在绘制线程执行 Lua 表达式。 */
final class HtmlBindings {
    static final Pattern PATH = Pattern.compile("[a-zA-Z_]\\w*(?:\\.[a-zA-Z_]\\w*|\\[[1-9][0-9]*])*");
    static final Pattern LOOP = Pattern.compile("([a-zA-Z_]\\w*)(?:\\s*,\\s*([a-zA-Z_]\\w*))?\\s+in\\s+(.+)");
    static final Pattern INLINE = Pattern.compile("\\{\\{([^{}]+)}}");
    // 每个键对应一位，解析声明和传播变化共用同一份顺序。
    private static final List<String> INHERITED = List.of("color", "font-size", "white-space", "text-align");
    private static final int MAX_ROWS = 4096;

    private HtmlBindings() {}

    private static <T> T as(DataValue value, Class<T> type) {
        return DataObjectContents.codecOf(value).orElseThrow().registry().toJava(value, type);
    }

    @SuppressWarnings("unchecked")
    private static List<DataValue> list(DataValue value) { return as(value, List.class); }

    static DataValue read(DataObject source, String expr) {
        String path = expr.trim();
        if (!PATH.matcher(path).matches()) throw new IllegalArgumentException("绑定需要字段路径 " + path);
        if (path.startsWith("self.")) path = path.substring(5);
        if (path.indexOf('[') == -1) return source.get(path).orElse(null);
        DataValue value = null;
        for (String part : path.replace("[", ".").replace("]", "").split("\\.")) {
            if (Character.isDigit(part.charAt(0))) {
                if (value == null || !DataTypes.LIST.equals(value.type())) return null;
                List<DataValue> array = list(value);
                int index = Integer.parseInt(part) - 1;
                if (index >= array.size()) return null;
                value = array.get(index);
            } else {
                if (value != null) {
                    if (!DataTypes.OBJECT.equals(value.type())) return null;
                    source = as(value, DataObject.class);
                }
                value = source.values().get(part);
            }
            if (value == null || value.isNull()) return null;
        }
        return value;
    }

    private static String string(DataObject source, String path) {
        DataValue value = read(source, path);
        if (value == null || value.isNull()) return "";
        var type = value.type();
        if (DataTypes.STRING.equals(type)) return as(value, String.class);
        if (DataTypes.BOOLEAN.equals(type)) return as(value, Boolean.class).toString();
        if (DataTypes.LONG.equals(type)) return Long.toString(as(value, Number.class).longValue());
        if (DataTypes.DOUBLE.equals(type)) return Double.toString(as(value, Number.class).doubleValue());
        return "";
    }

    static Map<String, String> resolve(SimpleRenderNode node) {
        var result = new LinkedHashMap<>(node.identity.declarations());
        var data = node.root.data;
        var attrs = node.attrs();
        var registry = node.root.registry;
        if (attrs.containsKey("style")) result.putAll(SimpleCssParser.parseDeclarations(attrs.get("style")));
        result.replaceAll((key, raw) -> INLINE.matcher(raw).replaceAll(
                match -> Matcher.quoteReplacement(string(data, match.group(1)))));
        result.keySet().removeIf(key -> !registry.contains(HtmlRegister.Domain.CSS, key)
                && !registry.contains(HtmlRegister.Domain.LAYOUT, key));
        for (var attr : attrs.entrySet()) {
            String key = attr.getKey();
            if (node.declaration.events().containsKey(key) || key.equals("style") || key.endsWith(":")) continue;
            if (registry.contains(HtmlRegister.Domain.CSS, key) || registry.contains(HtmlRegister.Domain.LAYOUT, key)) continue;
            String raw = attr.getValue();
            String value = raw.contains("{{") ? INLINE.matcher(raw).replaceAll(
                    match -> Matcher.quoteReplacement(string(data, match.group(1)))) : raw;
            result.put(key, value);
        }
        for (var attr : attrs.entrySet()) {
            String name = attr.getKey();
            if (!name.endsWith(":") || node.declaration.events().containsKey(name)) continue;
            name = name.substring(0, name.length() - 1);
            result.put(name, string(data, attr.getValue()));
        }
        if (result.containsKey("w")) result.putIfAbsent("width", result.get("w"));
        if (result.containsKey("h")) result.putIfAbsent("height", result.get("h"));
        if ("cols".equals(result.get("display"))) {
            result.put("display", "flex");
            result.putIfAbsent("direction", "column");
        } else if ("rows".equals(result.get("display"))) {
            result.put("display", "flex");
            result.putIfAbsent("direction", "row");
        }
        // 子作用域的顶层节点隔着布局容器，继承的样式仍由宿主提供。
        var parent = node.parent() instanceof SimpleRenderNode direct ? direct : node.root.host;
        node.inheritedMask = 0;
        if (parent != null) {
            for (int i = 0; i < INHERITED.size(); i++) {
                String name = INHERITED.get(i);
                if (result.containsKey(name)) continue;
                // 父级尚未声明的键也需要跟踪，热更新时可能新增这项样式。
                node.inheritedMask |= 1 << i;
                String inherited = parent.values().get(name);
                if (inherited != null) result.put(name, inherited);
            }
        }
        return result;
    }

    static int changedInheritance(Map<String,String> before, Map<String,String> after) {
        int changed = 0;
        for (int i = 0; i < INHERITED.size(); i++) {
            String name = INHERITED.get(i);
            if (!Objects.equals(before.get(name), after.get(name))) changed |= 1 << i;
        }
        return changed;
    }

    static boolean enabled(DataObject source, String condition) {
        String test = condition.trim();
        boolean negate = test.startsWith("!") || test.startsWith("not ");
        if (negate) test = test.substring(test.startsWith("!") ? 1 : 4).trim();
        boolean result = switch (test) {
            case "true" -> true;
            case "false", "nil" -> false;
            default -> {
                var value = read(source, test);
                yield value != null && !value.isNull() && (!value.type().equals(DataTypes.BOOLEAN)
                        || as(value, Boolean.class));
            }
        };
        return negate != result;
    }

    static Map<Object, DataObject> rows(SimpleRenderNode host, String expression) {
        DataObject data = host.root.data;
        var loop = LOOP.matcher(expression.trim());
        if (!loop.matches() || loop.group(1).equals(loop.group(2))) {
            throw new IllegalArgumentException("for 格式为 item[, index] in items " + expression);
        }
        DataValue collection = read(data, loop.group(3));
        if (collection == null || collection.isNull()) return Map.of();
        var entries = new LinkedHashMap<Object, DataValue>();
        if (collection.type().equals(DataTypes.LIST)) {
            for (var item : list(collection)) entries.put(entries.size() + 1, item);
        } else if (collection.type().equals(DataTypes.OBJECT)) {
            entries.putAll(as(collection, DataObject.class).values());
        } else throw new IllegalArgumentException("for 来源需要数组或表");
        if (entries.size() > MAX_ROWS) throw new IllegalArgumentException("for 超过实例上限 " + MAX_ROWS);
        String trackBy = host.values().getOrDefault("track-by", "");
        Map<Object, DataObject> result = new LinkedHashMap<>();
        for (var entry : entries.entrySet()) {
            var local = data.with(loop.group(1), entry.getValue());
            if (loop.group(2) != null) local = local.with(loop.group(2), entry.getKey());
            Object identity = entry.getKey();
            if (!trackBy.isEmpty()) {
                var field = read(local, loop.group(1) + "." + trackBy);
                if (field == null || DataTypes.structural(field.type())) {
                    throw new IllegalArgumentException("track-by 需要标量字段 " + trackBy);
                }
                identity = field;
            }
            if (result.putIfAbsent(identity, local) != null) throw new IllegalArgumentException("for 出现重复实例键");
        }
        return result;
    }
}

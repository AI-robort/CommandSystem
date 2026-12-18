package org.blackhuhu.commandsystem.util.data_object;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.data.Value;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;

/** 差量的键、顺序和版本只描述可传输数据。 */
final class Delta {
    private static final Set<String> REQUIRED = Set.of("baseRevision", "targetRevision", "set", "remove");

    private Delta() {}

    private static Map<String, DataValue> data(Map<String, Value> values) {
        var result = new LinkedHashMap<String, DataValue>();
        values.forEach((key, value) -> {
            if (value instanceof DataValue field) result.put(key, field);
        });
        return result;
    }

    static boolean sameData(Map<String, Value> left, Map<String, Value> right) {
        var a = data(left);
        var b = data(right);
        if (!List.copyOf(a.keySet()).equals(List.copyOf(b.keySet()))) return false;
        for (var entry : a.entrySet()) if (!same(entry.getValue(), b.get(entry.getKey()))) return false;
        return true;
    }

    private static boolean same(DataValue a, DataValue b) {
        if (Objects.equals(a, b)) return true;
        if (a == null || !a.type().equals(b.type())) return false;
        if (DataTypes.OBJECT.equals(a.type())) {
            return a instanceof org.blackhuhu.commandsystem.util.data_object.DataValue first
                    && b instanceof org.blackhuhu.commandsystem.util.data_object.DataValue second
                    && first.dataVersion().equals(second.dataVersion());
        }
        if (DataTypes.LIST.equals(a.type()) && a instanceof org.blackhuhu.commandsystem.util.data_object.DataValue first
                && b instanceof org.blackhuhu.commandsystem.util.data_object.DataValue second) {
            var left = first.registry().list(a);
            var right = second.registry().list(b);
            if (left.size() != right.size()) return false;
            for (int i = 0; i < left.size(); i++) if (!same(left.get(i), right.get(i))) return false;
            return true;
        }
        return false;
    }

    static DataObject diff(DataObject base, DataObject target) {
        var fields = data(base.values());
        return create(base.revision(), fields.keySet(), target, (name, field) -> same(fields.get(name), field));
    }

    static DataObject create(UUID base, Set<String> keys, DataObject target, BiPredicate<String, DataValue> unchanged) {
        var codec = DataObjectContents.codecOf(target).orElseThrow(() -> new IllegalArgumentException("需要本地字段表"));
        var fields = data(target.values());
        UUID targetRevision = target.revision();
        var set = new LinkedHashMap<String, DataValue>();
        var remove = new ArrayList<String>();
        var resultingOrder = new ArrayList<String>();
        for (String name : keys) {
            if (fields.containsKey(name)) resultingOrder.add(name);
            else remove.add(name);
        }
        fields.forEach((name, field) -> {
            if (!keys.contains(name)) resultingOrder.add(name);
            if (!base.equals(targetRevision) && !unchanged.test(name, field))
                set.put(name, DataObjectContents.project(field));
        });
        var delta = codec.builder()
                .put("baseRevision", DataTypes.STRING, base.toString())
                .put("targetRevision", DataTypes.STRING, targetRevision.toString())
                .put("set", DataTypes.OBJECT, set)
                .put("remove", DataTypes.LIST, names(codec, remove));
        var order = List.copyOf(fields.keySet());
        if (!order.equals(resultingOrder)) delta.put("order", DataTypes.LIST, names(codec, order));
        return delta.build();
    }

    private static List<DataValue> names(DataObjectCodec codec, List<String> names) {
        return names.stream().map(key -> codec.registry().fromJava(DataTypes.STRING, key)).toList();
    }

    private static String text(DataObjectCodec codec, DataValue value) {
        if (!DataTypes.STRING.equals(value.type())) throw new IllegalArgumentException("增量元数据需要内置字符串");
        return codec.registry().toJava(value, String.class);
    }

    private static UUID revision(DataObjectCodec codec, DataObject delta, String key) {
        String text = text(codec, delta.getDataValue(key));
        UUID id = UUID.fromString(text);
        if (!id.toString().equalsIgnoreCase(text)) throw new IllegalArgumentException("修订标识格式错误 " + key);
        return id;
    }

    static DataObject apply(org.blackhuhu.commandsystem.util.data_object.DataObject base, DataObject delta) {
        var codec = base.codec;
        Set<String> keys = delta.values().keySet();
        boolean ordered = keys.contains("order");
        if (!keys.containsAll(REQUIRED) || keys.size() != REQUIRED.size() + (ordered ? 1 : 0)
                || DataObjectContents.hasLocal(delta)) {
            throw new IllegalArgumentException("增量字段非法或含有本地引用");
        }
        if (!base.revision().equals(revision(codec, delta, "baseRevision")))
            throw new IllegalStateException("增量基线不匹配，需要重新同步");
        UUID target = revision(codec, delta, "targetRevision");
        var updates = delta.getObject("set").values();
        var result = new LinkedHashMap<>(base.values());
        for (DataValue item : delta.getList("remove")) {
            String key = text(codec, item);
            if (updates.containsKey(key) || !(result.remove(key) instanceof DataValue))
                throw new IllegalArgumentException("增量删除键冲突、重复或不存在 " + key);
        }
        for (var entry : updates.entrySet()) {
            if (result.get(entry.getKey()) instanceof org.blackhuhu.commandsystem.api.data.LocalValue<?>)
                throw new IllegalArgumentException("增量不能覆盖本地字段 " + entry.getKey());
            result.put(entry.getKey(), entry.getValue());
        }
        if (ordered) {
            var pending = data(result);
            var order = delta.getList("order");
            if (order.size() != pending.size()) throw new IllegalArgumentException("增量顺序表长度错误");
            var sorted = new LinkedHashMap<String, Value>();
            var names = order.iterator();
            for (var entry : result.entrySet()) {
                if (!(entry.getValue() instanceof DataValue)) {
                    sorted.put(entry.getKey(), entry.getValue());
                    continue;
                }
                String key = text(codec, names.next());
                var value = pending.remove(key);
                if (value == null) throw new IllegalArgumentException("顺序表含有未知或重复键 " + key);
                sorted.put(key, value);
            }
            result = sorted;
        }
        codec.validate(result);
        if (target.equals(base.revision())) {
            if (!sameData(base.values(), result)) throw new IllegalArgumentException("内容变更后不可复用基线修订标识");
            return base;
        }
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(codec, target, result);
    }
}

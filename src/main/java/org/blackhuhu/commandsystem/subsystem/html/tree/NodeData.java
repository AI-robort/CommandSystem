package org.blackhuhu.commandsystem.subsystem.html.tree;

import org.blackhuhu.commandsystem.api.data.JavaValue;
import org.blackhuhu.commandsystem.api.data.Value;
import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderValues;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** 同一份参数快照供测量、排布和绘制读取。操作回调使用独立的可写副本。 */
class NodeData implements DataObject, RenderValues {
    final DataObject fields;
    private final Set<String> states;

    NodeData(DataObject fields, Set<String> states) {
        this.fields = fields;
        this.states = states;
    }

    /** 普通 Java 字段默认保留引用，页面参数中的嵌套 DataObject 也需要按提交时的内容固定。 */
    static DataObject snapshot(DataObject input) {
        return snapshot(input, new IdentityHashMap<>());
    }

    private static DataObject snapshot(DataObject input, IdentityHashMap<DataObject, DataObject> copies) {
        if (copies.containsKey(input)) {
            var done = copies.get(input);
            if (done == null) throw new IllegalArgumentException("HTML 参数存在循环引用");
            return done;
        }
        copies.put(input, null);
        var copy = input.copy();
        copy.values().forEach((key, value) -> {
            if (value.current() instanceof JavaValue<?> raw && raw.type() == null && raw.value() instanceof DataObject nested)
                copy.put(key, snapshot(nested, copies));
        });
        copies.put(input, copy);
        return copy;
    }

    // DataObject 的普通 Java 引用按身份比较。插值结果和 CSS 标量按值比较，避免同文案重复测量。
    static boolean same(ValueContainer left, ValueContainer right) {
        if (Objects.equals(left, right)) return true;
        if (left == null || right == null || left.current().type() != null || right.current().type() != null)
            return false;
        if (left.current() instanceof JavaValue<?> l && right.current() instanceof JavaValue<?> r) {
            Object a = l.value();
            return (a instanceof String || a instanceof Number || a instanceof Boolean || a instanceof Character)
                    && a.equals(r.value());
        }
        return false;
    }

    static boolean sameFields(DataObject left, DataObject right) {
        var a = left.values();
        var b = right.values();
        return a.size() == b.size() && a.entrySet().stream().allMatch(e -> same(e.getValue(), b.get(e.getKey())));
    }

    @Override public Set<String> getStates() { return states; }

    @Override public <T> Optional<T> get(String key, Class<T> type) {
        Objects.requireNonNull(type);
        if (key.isBlank()) throw new IllegalArgumentException("HTML 属性键为空白");
        return get(key).filter(value -> !value.current().isNull()).map(value -> value.toJava(type));
    }

    @Override public Optional<ValueContainer> get(String key) { return fields.get(key); }
    @Override public Map<String, ValueContainer> values() { return fields.values(); }
    @Override public DataObject with(String key, Value value) { return fields.with(key, value); }
    @Override public DataObject withLocal(String key, Object value) { return fields.withLocal(key, value); }
    @Override public DataObject without(String key) { return fields.without(key); }
    @Override public DataObject copy() { return fields.copy(); }
    @Override public void put(String key, Object value) { throw new UnsupportedOperationException("页面快照只读"); }
    @Override public void put(Map<String, ?> values) { throw new UnsupportedOperationException("页面快照只读"); }
}

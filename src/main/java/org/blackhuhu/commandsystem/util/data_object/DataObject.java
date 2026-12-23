package org.blackhuhu.commandsystem.util.data_object;

import org.blackhuhu.commandsystem.api.data.Value;
import org.blackhuhu.commandsystem.util.data_object.value.JavaValue;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 有序键值表。读写只处理键与容器。 */
public final class DataObject implements org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject {
    private final Map<String, ValueContainer> values = new LinkedHashMap<>();

    public DataObject() {}

    public DataObject(Map<String, ?> values) {
        if (values == null) throw new IllegalArgumentException("字段表不能为空");
        values.forEach((key, value) -> {
            checkKey(key);
            if (this.values.putIfAbsent(key, ValueContainer.input(value)) != null)
                throw new IllegalArgumentException("字段名重复 " + key);
        });
    }

    private static void checkKey(String key) {
        if (key == null || key.isEmpty()) throw new IllegalArgumentException("字段名不能为空");
    }

    private static void check(String key, Value value) {
        checkKey(key);
        if (value == null) throw new IllegalArgumentException("字段不能为空 " + key);
    }

    @Override public synchronized Map<String, org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer> values() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    @Override public synchronized Optional<org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer> get(String key) {
        checkKey(key);
        return Optional.ofNullable(values.get(key));
    }

    @Override public void put(String key, Object value) {
        checkKey(key);
        write(key, Input.capture(ValueContainer.input(value), null));
    }

    @Override public void put(Map<String, ?> fields) {
        if (fields == null) throw new IllegalArgumentException("字段表不能为空");
        Input.batch(fields, new IdentityHashMap<>()).forEach(this::write);
    }

    // 先固定整批来源，交换两个子对象的字段时，前一次写入不会改变后一次要读的内容。
    private record Input(ValueContainer field, Map<String, Input> children) {
        static Map<String, Input> batch(Map<?, ?> fields, IdentityHashMap<DataObject, Map<String, Input>> seen) {
            var batch = new LinkedHashMap<String, Input>();
            fields.forEach((key, value) -> {
                if (!(key instanceof String name)) throw new IllegalArgumentException("字段名必须为字符串");
                checkKey(name);
                if (batch.containsKey(name)) throw new IllegalArgumentException("字段名重复 " + name);
                batch.put(name, capture(ValueContainer.input(value), seen));
            });
            return batch;
        }

        static Input capture(ValueContainer field, IdentityHashMap<DataObject, Map<String, Input>> seen) {
            var source = field.source();
            if (!DataTypes.OBJECT.equals(source.type())) return new Input(field, null);
            var child = (DataObject) source.structure();
            if (seen == null) seen = new IdentityHashMap<>();
            var children = seen.get(child);
            if (children == null) {
                if (seen.containsKey(child)) throw new IllegalArgumentException("递归写入遇到循环引用");
                seen.put(child, null);
                children = batch(child.values(), seen);
                seen.put(child, children);
            }
            return new Input(field, children);
        }
    }

    private void write(String key, Input input) {
        ValueContainer previous;
        DataObject child;
        synchronized (this) {
            previous = values.get(key);
            if (input.children == null || previous == null || !DataTypes.OBJECT.equals(previous.source().type())) {
                values.put(key, input.field.forWrite(previous));
                return;
            }
            child = (DataObject) previous.source().structure();
        }
        // 不持有父锁递归。其他写入若已换掉父字段，旧操作不能把旧子对象挂回。
        input.children.forEach(child::write);
        synchronized (this) {
            if (values.get(key) == previous)
                values.put(key, ValueContainer.of(JavaValue.container(null, DataTypes.OBJECT, child)));
        }
    }

    @Override public DataObject with(String key, Value value) {
        check(key, value);
        var copy = copy();
        copy.values.put(key, copyField(ValueContainer.of(value), new IdentityHashMap<>()));
        return copy;
    }

    @Override public DataObject withLocal(String key, Object reference) {
        return with(key, new JavaValue<>(reference));
    }

    @Override public DataObject without(String key) {
        checkKey(key);
        var copy = copy();
        copy.values.remove(key);
        return copy;
    }

    /** 复制字段表、字段容器和协议子结构。普通 Java 引用保持原身份。 */
    @Override public DataObject copy() {
        return copyOf(this);
    }

    /** 宿主保存事务数据、授权依据或订阅键时隔离可写字段。本地 Java 引用保持原身份。 */
    public static DataObject copyOf(org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject source) {
        return copy(source, new IdentityHashMap<>());
    }

    private static DataObject copy(org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject source, IdentityHashMap<Object, Object> copies) {
        if (copies.get(source) instanceof DataObject existing) return existing;
        if (copies.containsKey(source)) throw new IllegalArgumentException("数据对象存在循环引用");
        copies.put(source, null);
        var copy = new DataObject();
        source.values().forEach((key, value) -> copy.values.put(key, copyField(value, copies)));
        copies.put(source, copy);
        return copy;
    }

    private static ValueContainer copyField(org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer field, IdentityHashMap<Object, Object> copies) {
        ValueNode source = ValueNode.source(field.current());
        if (copies.get(source) instanceof ValueContainer existing) return existing;
        if (copies.containsKey(source)) throw new IllegalArgumentException("字段存在循环引用");
        copies.put(source, null);
        Object container = null;
        if (DataTypes.OBJECT.equals(source.type())) {
            container = copy((DataObject) source.structure(), copies);
        } else if (DataTypes.LIST.equals(source.type())) {
            container = ((List<?>) source.structure()).stream()
                    .map(item -> copyField(ValueContainer.field(item), copies)).toList();
        }
        ValueContainer result = ValueContainer.of(source.fresh(container));
        copies.put(source, result);
        return result;
    }

    @Override public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof DataObject that)) return false;
        var left = values();
        var right = that.values();
        if (left.size() != right.size()) return false;
        var entries = right.entrySet().iterator();
        for (var entry : left.entrySet()) if (!entry.equals(entries.next())) return false;
        return true;
    }

    @Override public int hashCode() { return values().hashCode(); }
}

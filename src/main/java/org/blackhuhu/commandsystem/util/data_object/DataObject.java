package org.blackhuhu.commandsystem.util.data_object;

import org.blackhuhu.commandsystem.api.data.Value;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.util.data_object.codec.ValueNode;
import org.blackhuhu.commandsystem.util.data_object.java.JavaValue;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;

/** 有序键值表。使用原始键，只有调用方传入编解码器时才转换字段。 */
public final class DataObject implements org.blackhuhu.commandsystem.api.DataObject {
    private final Map<String, Value> values = new LinkedHashMap<>();

    public DataObject() {}

    public DataObject(Map<String, ? extends Value> values) {
        if (values == null) throw new IllegalArgumentException("字段表不能为空");
        values.forEach((key, value) -> {
            check(key, value);
            if (this.values.putIfAbsent(key, value) != null) throw new IllegalArgumentException("字段名重复 " + key);
        });
    }

    private static void checkKey(String key) {
        if (key == null || key.isEmpty()) throw new IllegalArgumentException("字段名不能为空");
    }

    private static void check(String key, Value value) {
        checkKey(key);
        if (value == null) throw new IllegalArgumentException("字段不能为空 " + key);
    }

    @Override public synchronized Map<String, Value> values() {
        var result = new LinkedHashMap<String, Value>();
        for (var item : values.entrySet()) {
            Value current = ValueNode.current(item.getValue());
            if (item.getValue() != current) item.setValue(current);
            result.put(item.getKey(), current);
        }
        return Collections.unmodifiableMap(result);
    }

    @Override public synchronized Optional<Value> get(String key) {
        checkKey(key);
        return Optional.ofNullable(select(key));
    }

    // 直接转换 Value 或从共享键读数也能移动环入口。读到变化就换掉映射，不走 put 的断链逻辑。
    private Value select(String key) {
        Value held = values.get(key);
        Value current = ValueNode.current(held);
        if (held != current) values.put(key, current);
        return current;
    }

    @Override public <T> T get(String key, DataObjectCodec codec, Class<T> expectedType) {
        var field = get(key).orElseThrow(() -> new NoSuchElementException("字段不存在 " + key));
        T result = codec.toJava(field, expectedType);
        if (ValueNode.current(field) != field) {
            synchronized (this) {
                // 只刷新此刻仍由该键持有的环，不把在途转换的旧字段写回。
                select(key);
            }
        }
        return result;
    }

    @Override public void put(String key, Value value) {
        check(key, value);
        write(key, Input.capture(value, null));
    }

    @Override public void put(Map<String, ?> fields) {
        if (fields == null) throw new IllegalArgumentException("字段表不能为空");
        Input.batch(fields, new IdentityHashMap<>()).forEach(this::write);
    }

    // 先固定整批来源，交换两个子对象的字段时，前一次写入不会改变后一次要读的内容。
    private record Input(Value field, Map<String, Input> children) {
        static Map<String, Input> batch(Map<?, ?> fields, IdentityHashMap<DataObject, Map<String, Input>> seen) {
            var batch = new LinkedHashMap<String, Input>();
            fields.forEach((key, value) -> {
                if (!(key instanceof String name)) throw new IllegalArgumentException("字段名必须为字符串");
                checkKey(name);
                if (batch.containsKey(name)) throw new IllegalArgumentException("字段名重复 " + name);
                Value field = value instanceof Value v ? v : new JavaValue<>(value);
                batch.put(name, capture(field, seen));
            });
            return batch;
        }

        static Input capture(Value field, IdentityHashMap<DataObject, Map<String, Input>> seen) {
            var source = ValueNode.source(field);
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
        Value previous;
        DataObject child;
        synchronized (this) {
            previous = values.get(key);
            if (input.children == null || previous == null || !DataTypes.OBJECT.equals(previous.type())) {
                values.put(key, ValueNode.forWrite(input.field, previous));
                return;
            }
            child = (DataObject) ValueNode.source(previous).structure();
        }
        // 不持有父锁递归。其他写入若已换掉父字段，旧操作不能把旧子对象挂回。
        input.children.forEach(child::write);
        synchronized (this) {
            if (ValueNode.source(values.get(key)) == ValueNode.source(previous))
                values.put(key, JavaValue.container(null, DataTypes.OBJECT, child));
        }
    }

    @Override public DataObject with(String key, Value value) {
        check(key, value);
        var copy = copyOf(this);
        copy.values.put(key, copyField(value, new IdentityHashMap<>()));
        return copy;
    }

    @Override public DataObject withLocal(String key, Object reference) {
        return with(key, new JavaValue<>(reference));
    }

    @Override public DataObject without(String key) {
        checkKey(key);
        var copy = copyOf(this);
        copy.values.remove(key);
        return copy;
    }

    /** 宿主保存事务数据、授权依据或订阅键时隔离可写字段。本地 Java 引用保持原身份。 */
    public static DataObject copyOf(org.blackhuhu.commandsystem.api.DataObject source) {
        return copy(source, new IdentityHashMap<>());
    }

    private static DataObject copy(org.blackhuhu.commandsystem.api.DataObject source, IdentityHashMap<Object, Object> copies) {
        if (copies.get(source) instanceof DataObject existing) return existing;
        if (copies.containsKey(source)) throw new IllegalArgumentException("数据对象存在循环引用");
        copies.put(source, null);
        var copy = new DataObject();
        source.values().forEach((key, value) -> copy.values.put(key, copyField(value, copies)));
        copies.put(source, copy);
        return copy;
    }

    private static Value copyField(Value field, IdentityHashMap<Object, Object> copies) {
        ValueNode source = ValueNode.source(field);
        if (copies.get(source) instanceof Value existing) return existing;
        if (copies.containsKey(source)) throw new IllegalArgumentException("字段存在循环引用");
        copies.put(source, null);
        Object container = null;
        if (DataTypes.OBJECT.equals(source.type())) {
            container = copy((DataObject) source.structure(), copies);
        } else if (DataTypes.LIST.equals(source.type())) {
            container = ((List<?>) source.structure()).stream().map(item -> copyField((Value) item, copies)).toList();
        }
        Value result = source.fresh(container);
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

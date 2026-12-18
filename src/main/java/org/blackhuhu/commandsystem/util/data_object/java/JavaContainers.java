package org.blackhuhu.commandsystem.util.data_object.java;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.data.LocalValue;
import org.blackhuhu.commandsystem.api.data.Value;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;
import org.blackhuhu.commandsystem.util.data_object.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.util.data_object.codec.DataObjectCodec;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 一次导入共享深度、总元素额度和当前递归栈。不同路径可以引用同一个无环容器。 */
public final class JavaContainers {
    private final DataCodecRegistry registry;
    private final DataObjectCodec codec;
    private final IdentityHashMap<Object, Boolean> path = new IdentityHashMap<>();
    private final DataObjectCodec.Traversal traversal;

    public JavaContainers(DataObjectCodec codec, DataCodecRegistry registry) {
        this.registry = registry;
        this.codec = codec;
        traversal = codec.new Traversal();
    }

    public DataObject fromMap(Map<String, ?> fields) {
        return (DataObject) wrap(DataTypes.OBJECT, fields, 1).content();
    }

    public DataValue convert(DataType type, Object input) {
        return wrap(type, input, 1);
    }

    private DataValue element(Object value, int depth, String location) {
        try {
            if (value == null) return codec.fromJava(null);
            if (value instanceof DataValue field) {
                traversal.embedded(field, depth);
                return codec.fromJava(field);
            }
            DataType type = registry.inferJavaType(value).orElseThrow(() ->
                    new IllegalArgumentException("无法推断唯一的数据类型 " + value.getClass().getName()));
            return DataTypes.structural(type) ? wrap(type, value, depth) : codec.fromJava(type, value);
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException(location + " -> " + error.getMessage(), error);
        }
    }

    private org.blackhuhu.commandsystem.util.data_object.DataValue wrap(DataType type, Object input, int depth) {
        if (depth > codec.limits().depth()) throw new IllegalArgumentException("超过嵌套深度");
        if (path.put(input, true) != null) throw new IllegalArgumentException("容器存在循环引用");
        try {
            if (DataTypes.OBJECT.equals(type)) {
                if (input instanceof DataObject object) {
                    var frozen = object instanceof org.blackhuhu.commandsystem.util.data_object.DataObject
                            ? object : new org.blackhuhu.commandsystem.util.data_object.DataObject(object.values());
                    var field = new org.blackhuhu.commandsystem.util.data_object.DataValue(type, frozen);
                    traversal.embedded(field, depth);
                    return field;
                }
                if (!(input instanceof Map<?, ?> map)) throw new IllegalArgumentException("需要 Map 或 DataObject");
                traversal.consume(map.size(), depth, true);
                Map<String, Value> fields = new LinkedHashMap<>();
                for (var entry : map.entrySet()) {
                    if (!(entry.getKey() instanceof String key)) throw new IllegalArgumentException("Map 键必须为字符串");
                    codec.key(key);
                    if (fields.containsKey(key)) throw new IllegalArgumentException("重复字段 " + key);
                    fields.put(key, entry.getValue() instanceof LocalValue<?> local
                            ? local : element(entry.getValue(), depth + 1, key));
                }
                var object = new org.blackhuhu.commandsystem.util.data_object.DataObject(fields);
                return new org.blackhuhu.commandsystem.util.data_object.DataValue(type, object);
            }
            if (!(input instanceof List<?> list)) throw new IllegalArgumentException("需要列表");
            traversal.consume(list.size(), depth, false);
            List<DataValue> fields = new ArrayList<>();
            for (Object item : list) fields.add(element(item, depth + 1, "[" + fields.size() + "]"));
            return new org.blackhuhu.commandsystem.util.data_object.DataValue(type, fields);
        } finally {
            path.remove(input);
        }
    }

}

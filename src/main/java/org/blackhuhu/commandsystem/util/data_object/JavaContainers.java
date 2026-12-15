package org.blackhuhu.commandsystem.util.data_object;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.DataValue;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 一次导入共享深度、总元素额度和当前递归栈。不同路径可以引用同一个无环容器。 */
final class JavaContainers {
    private final DataCodecRegistryImpl registry;
    private final DataObjectCodecImpl codec;
    private final IdentityHashMap<Object, Boolean> path = new IdentityHashMap<>();
    private final DataObjectCodecImpl.Traversal traversal;

    JavaContainers(DataCodecRegistryImpl registry) {
        this.registry = registry;
        codec = registry.codec();
        traversal = codec.new Traversal();
    }

    DataValue convert(DataType type, Object input) {
        return wrap(type, input, 1);
    }

    private DataValue element(Object value, int depth, String location) {
        try {
            if (value == null) return registry.nullValue();
            if (value instanceof DataValue field) {
                traversal.embedded(field, depth);
                return field;
            }
            if (value instanceof List) return wrap(DataTypes.LIST, value, depth);
            if (value instanceof Map || value instanceof DataObject) return wrap(DataTypes.OBJECT, value, depth);
            return registry.fromJava(value);
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException(location + " -> " + error.getMessage(), error);
        }
    }

    private DataValue wrap(DataType type, Object input, int depth) {
        if (depth > codec.limits().depth()) throw new IllegalArgumentException("超过嵌套深度");
        if (path.put(input, true) != null) throw new IllegalArgumentException("容器存在循环引用");
        try {
            if (DataTypes.OBJECT.equals(type)) {
                if (input instanceof DataObject object) {
                    // 同一进程直接嵌套时保留字段归属。跨端隔离由发送和解包边界负责。
                    if (!(object instanceof ObjectSnapshot)) {
                        codec.validate(object.values());
                        object = new ObjectSnapshot(codec, java.util.Objects.requireNonNull(object.revision()), object.values());
                    }
                    DataValue field = registry.container(type, null, object);
                    if (depth > 1 || ((ObjectSnapshot) object).codec != codec) traversal.embedded(field, depth);
                    return field;
                }
                if (!(input instanceof Map<?, ?> map)) throw new IllegalArgumentException("需要 Map 或 DataObject");
                traversal.consume(map.size(), depth, true);
                Map<String, DataValue> fields = new LinkedHashMap<>();
                for (var entry : map.entrySet()) {
                    if (!(entry.getKey() instanceof String key)) throw new IllegalArgumentException("Map 键必须为字符串");
                    codec.key(key);
                    if (fields.containsKey(key)) throw new IllegalArgumentException("重复字段 " + key);
                    fields.put(key, element(entry.getValue(), depth + 1, key));
                }
                return registry.container(type, null, new ObjectSnapshot(codec, UUID.randomUUID(), fields));
            }
            if (!(input instanceof List<?> list)) throw new IllegalArgumentException("需要列表");
            traversal.consume(list.size(), depth, false);
            List<DataValue> fields = new ArrayList<>();
            for (Object item : list) fields.add(element(item, depth + 1, "[" + fields.size() + "]"));
            return registry.container(type, null, List.copyOf(fields));
        } finally {
            path.remove(input);
        }
    }

}

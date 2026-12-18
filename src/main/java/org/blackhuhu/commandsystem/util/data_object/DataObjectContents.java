package org.blackhuhu.commandsystem.util.data_object;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.data.Value;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.util.data_object.codec.DataCodecRegistry;

import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.Optional;

/** 同端发布保留原始引用，授权和差量单独检查可传输字段。 */
public final class DataObjectContents {
    private DataObjectContents() {}

    public static Optional<DataObjectCodec> codecOf(DataObject object) {
        return object instanceof org.blackhuhu.commandsystem.util.data_object.DataObject local
                ? Optional.of(local.codec) : Optional.empty();
    }

    public static Optional<DataObjectCodec> codecOf(DataValue value) {
        return value instanceof org.blackhuhu.commandsystem.util.data_object.DataValue field
                ? Optional.of(field.registry().codec()) : Optional.empty();
    }

    /** 宿主只发布受管快照。构建时已经隔离可变输入，同端传递无需再复制整棵树。 */
    public static DataObject readOnly(DataObject source) {
        if (!(source instanceof org.blackhuhu.commandsystem.util.data_object.DataObject))
            throw new IllegalArgumentException("需要受管的字段表");
        return source;
    }

    /** 外部实现可能持有可变状态。按字段类别在导入边界固定字节或引用身份。 */
    static Value snapshot(DataCodecRegistry registry, Value value) {
        if (value instanceof org.blackhuhu.commandsystem.util.data_object.DataValue || value instanceof LocalValue<?>)
            return value;
        if (value instanceof org.blackhuhu.commandsystem.api.data.LocalValue<?> local)
            return new LocalValue<>(local.value());
        if (value instanceof DataValue data) return registry.fromBytes(data.type(), data.bytes());
        throw new IllegalArgumentException("字段不能为空");
    }

    public static boolean hasLocal(DataObject object) {
        return object.values().values().stream().anyMatch(DataObjectContents::hasLocal);
    }

    static boolean hasLocal(Value value) {
        if (!(value instanceof DataValue field)) return true;
        if (!DataTypes.OBJECT.equals(field.type()) && !DataTypes.LIST.equals(field.type())) return false;
        DataCodecRegistry registry = registry(field);
        if (DataTypes.OBJECT.equals(field.type())) return hasLocal(registry.object(field));
        return registry.list(field).stream().anyMatch(DataObjectContents::hasLocal);
    }

    private static DataCodecRegistry registry(DataValue value) {
        if (value instanceof org.blackhuhu.commandsystem.util.data_object.DataValue field) return field.registry();
        throw new IllegalArgumentException("需要受管的容器字段");
    }

    /** 生成内存差量也不能泄露引用。只复制含有本地字段的容器，标量无需编码。 */
    static DataValue project(DataValue field) {
        if (!hasLocal(field)) return field;
        var registry = registry(field);
        if (DataTypes.LIST.equals(field.type())) {
            var list = registry.list(field).stream().map(DataObjectContents::project).toList();
            return registry.fromJava(DataTypes.LIST, list);
        }
        var source = registry.object(field);
        var fields = new LinkedHashMap<String, Value>();
        source.values().forEach((key, item) -> {
            if (item instanceof DataValue data) fields.put(key, project(data));
        });
        var filtered = new org.blackhuhu.commandsystem.util.data_object.DataObject(registry.codec(), source.revision(), fields);
        return registry.fromJava(DataTypes.OBJECT, filtered);
    }

    public static boolean same(DataObject left, DataObject right) {
        return left == right || codecOf(left).map(codec -> same(codec, left, right)).orElse(false);
    }

    public static boolean same(DataObjectCodec objects, DataObject left, DataObject right) {
        if (left == right) return true;
        if (left.values().size() != right.values().size()) return false;
        var entries = right.values().entrySet().iterator();
        for (var a : left.values().entrySet()) {
            var b = entries.next();
            if (!a.getKey().equals(b.getKey()) || !same(objects, a.getValue(), b.getValue())) return false;
        }
        return true;
    }

    private static boolean same(DataObjectCodec objects, Value left, Value right) {
        if (Objects.equals(left, right)) return true;
        if (!(left instanceof DataValue a) || !(right instanceof DataValue b) || !a.type().equals(b.type())) return false;
        if (DataTypes.OBJECT.equals(a.type())) return same(objects, registry(a).object(a), registry(b).object(b));
        if (!DataTypes.LIST.equals(a.type())) return false;
        var first = registry(a).list(a);
        var second = registry(b).list(b);
        if (first.size() != second.size()) return false;
        for (int i = 0; i < first.size(); i++) if (!same(objects, first.get(i), second.get(i))) return false;
        return true;
    }
}

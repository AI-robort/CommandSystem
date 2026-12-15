package org.blackhuhu.commandsystem.util.data_object;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;

import java.util.LinkedHashMap;
import java.util.Optional;

/** 比较字段顺序、类型和内容。嵌套对象每次构建产生的随机修订号不属于业务内容。 */
public final class DataObjectContents {
    private DataObjectContents() {}

    /** 沿用初始化快照所在逻辑端的类型索引和编解码限额。 */
    public static Optional<DataObjectCodec> codecOf(DataObject object) {
        return object instanceof ObjectSnapshot snapshot ? Optional.of(snapshot.codec) : Optional.empty();
    }

    /** 直接从所属端转换独立字段，不将它重新装入另一份内置表。 */
    public static Optional<DataObjectCodec> codecOf(DataValue value) {
        return value instanceof DataValueImpl field ? Optional.of(field.registry.codec()) : Optional.empty();
    }

    /** 监听整批提交，调用者持有回调，旧表不延长持有者的生命。 */
    public static void observe(DataObject source, Runnable listener) {
        if (source instanceof ObjectSnapshot object) object.listen(java.util.Objects.requireNonNull(listener));
    }

    /** 账号和清单在发布前脱离调用方的可变字段图，保持协议修订标识。 */
    public static DataObject readOnly(DataObject source) {
        if (!(source instanceof ObjectSnapshot object)) throw new IllegalArgumentException("需要受管的字段表");
        if (object.readOnly) return source;
        var stamp = object.stamp();
        var fields = new LinkedHashMap<String, DataValue>();
        object.values().forEach((name, value) -> {
            if (!(value instanceof DataValueImpl field)) throw new IllegalArgumentException("无法隔离外部字段 " + name);
            fields.put(name, field.readOnlyCopy());
        });
        var result = new ObjectSnapshot(object.codec, object.revision(), fields);
        result.readOnly = true;
        if (!stamp.same(source.stamp())) throw new java.util.ConcurrentModificationException("发布期间数据更新");
        return result;
    }

    public static boolean same(DataObject left, DataObject right) {
        if (left instanceof ObjectSnapshot snapshot) return same(snapshot.codec, left, right);
        return left.equals(right);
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

    private static boolean same(DataObjectCodec objects, DataValue a, DataValue b) {
        if (a == b) return true;
        var left = DataCodecRegistryImpl.shape(a);
        if (!java.util.Objects.equals(left, DataCodecRegistryImpl.shape(b))) return false;
        if (DataTypes.OBJECT.equals(left)) return same(objects,
                codecOf(a).orElse(objects).registry().toJava(a, DataObject.class),
                codecOf(b).orElse(objects).registry().toJava(b, DataObject.class));
        if (!DataTypes.LIST.equals(left)) return ObjectSnapshot.sameValue(a, b);
        var first = objects.builder().put("v", a).build().getList("v");
        var second = objects.builder().put("v", b).build().getList("v");
        if (first.size() != second.size()) return false;
        for (int i = 0; i < first.size(); i++) if (!same(objects, first.get(i), second.get(i))) return false;
        return true;
    }
}

package org.blackhuhu.commandsystem.util.data_object;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;

import java.util.Optional;

/** 比较字段顺序、类型和内容。嵌套对象每次构建产生的随机修订号不属于业务内容。 */
public final class DataObjectContents {
    private DataObjectContents() {}

    /** 沿用初始化快照所在逻辑端的类型索引和编解码限额。 */
    public static Optional<DataObjectCodec> codecOf(DataObject object) {
        return object instanceof ObjectSnapshot snapshot ? Optional.of(snapshot.codec) : Optional.empty();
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
        if (!a.type().equals(b.type())) return false;
        if (DataTypes.OBJECT.equals(a.type())) return same(objects, objects.decode(a.bytes()), objects.decode(b.bytes()));
        if (!DataTypes.LIST.equals(a.type())) return ObjectSnapshot.sameValue(a, b);
        var first = objects.builder().put("v", a).build().getList("v");
        var second = objects.builder().put("v", b).build().getList("v");
        if (first.size() != second.size()) return false;
        for (int i = 0; i < first.size(); i++) if (!same(objects, first.get(i), second.get(i))) return false;
        return true;
    }
}

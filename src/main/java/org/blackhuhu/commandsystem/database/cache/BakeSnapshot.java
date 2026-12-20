package org.blackhuhu.commandsystem.database.cache;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.util.data_object.ValueNode;

import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;

/** 整包协议允许跳过运行期引用，烘焙必须先逐层检查，不能把残缺结果当作成品。 */
public final class BakeSnapshot {
    private BakeSnapshot() {}

    public static byte[] encode(DataObject object) {
        var codec = DataObjectTypeRegister.shared();
        if (!complete(object)) return null;
        return codec.objectCodec().encode(object, codec);
    }

    public static boolean complete(DataObject object) {
        return complete(object.values().values(), new IdentityHashMap<>(), DataObjectTypeRegister.shared().limits().depth());
    }

    private static boolean complete(Collection<?> fields, IdentityHashMap<Object, Boolean> seen, int depth) {
        if (depth < 0) return false;
        for (var item : fields) {
            ValueContainer field = (ValueContainer) item;
            var node = ValueNode.source(field.current());
            if (seen.put(node, true) != null) continue;
            if (!node.structured()) {
                if (field.toBytes() == null) return false;
            } else {
                var nested = node.structure();
                var children = nested instanceof DataObject object ? object.values().values() : (List<?>) nested;
                if (!complete(children, seen, depth - 1)) return false;
            }
        }
        return true;
    }

    public static DataObject decode(byte[] bytes) {
        var codec = DataObjectTypeRegister.shared();
        return codec.objectCodec().decode(bytes, codec);
    }
}

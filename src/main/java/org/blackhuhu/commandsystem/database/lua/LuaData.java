package org.blackhuhu.commandsystem.database.lua;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.util.data_object.codec.SnapshotCodec;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 账号快照只使用现有数据对象协议。位置单独编码，保留空参数、中间和末尾的显式 nil。 */
final class LuaData {
    private LuaData() {}

    static DataObject object(Map<String, ?> fields) {
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(fields);
    }

    static DataObject child(DataObject data, String key) {
        return data.get(key).orElseThrow().toJava(DataObject.class);
    }

    /** 按页、按键提交。保留其他字段的容器身份，以便挂起的协程判断哪些工作副本仍然有效。 */
    static Map<String, DataObject> merge(Map<String, DataObject> current, Map<String, DataObject> observed,
                                         Map<String, DataObject> writes) {
        var next = new LinkedHashMap<>(current);
        writes.forEach((path, patch) -> {
            var original = observed.get(path);
            var live = current.get(path);
            var values = new LinkedHashMap<String, ValueContainer>();
            if (live != null) values.putAll(live.values());
            patch.values().forEach((key, value) -> {
                if (original != live && values.get(key) != (original == null ? null : original.get(key).orElse(null)))
                    throw new IllegalStateException("Lua 私有字段已被其他调用替换 " + path + " / " + key);
                values.put(key, value);
            });
            next.put(path, object(values));
        });
        return Map.copyOf(next);
    }

    static String text(DataObject data, String key) {
        return data.get(key).orElseThrow().toJava(String.class);
    }

    static DataObject positions(Iterable<?> items) {
        var data = object(Map.of());
        int index = 0;
        for (Object item : items) data.put(Integer.toString(index++), item);
        return data;
    }

    static List<ValueContainer> values(DataObject data) {
        int count = data.values().size();
        var items = new ArrayList<ValueContainer>(count);
        for (int i = 0; i < count; i++) items.add(data.get(Integer.toString(i)).orElseThrow());
        return List.copyOf(items);
    }

    static DataObject copy(DataObject value) {
        var bytes = SnapshotCodec.encode(value);
        if (bytes == null) throw new IllegalArgumentException("Lua 私有值或调用参数不能完整保存");
        return SnapshotCodec.decode(bytes);
    }

    static List<ValueContainer> copyArgs(List<ValueContainer> args) {
        return values(copy(positions(List.copyOf(args))));
    }
}

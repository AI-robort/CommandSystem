package org.blackhuhu.commandsystem.subsystem.lua;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.util.data_object.snapshot.LuaSnapshot;
import org.squiddev.cobalt.LuaTable;
import org.squiddev.cobalt.LuaValue;

import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/** 片段内用原始 Lua 值。交接时只交换独立的协议值，不能把可变 Lua 表交给另一个线程。 */
final class LuaFields {
    private static final class Field {
        ValueContainer source;
        LuaValue value;
        byte[] table;
        boolean assigned;

        Field(ValueContainer source) { this.source = source; }
    }

    private DataObject base;
    private final Map<String, Field> working = new HashMap<>();

    LuaFields(DataObject fields) { base = fields; }

    private ValueContainer source(String key) { return base == null ? null : base.get(key).orElse(null); }

    void refresh(DataObject current) {
        // 其他帧或 Java 替换过的字段必须重读，不能用挂起前的缓存覆盖它。
        base = current;
        working.entrySet().removeIf(entry -> source(entry.getKey()) != entry.getValue().source);
    }

    LuaValue read(String name, LuaSnapshot fallback) {
        var cached = working.get(name);
        if (cached != null) return cached.value;
        var field = new Field(source(name));
        if (field.source == null && fallback == null) return null;
        field.value = field.source == null ? fallback.copy() : field.source.toLua();
        if (field.value == null) throw new IllegalArgumentException("私有字段缺少 Lua 转换器 " + name);
        if (field.value instanceof LuaTable) field.table = freeze(field.value).toBytes();
        working.put(name, field);
        return field.value;
    }

    void write(String name, LuaValue value) {
        var field = working.computeIfAbsent(name, key -> new Field(source(key)));
        field.value = value;
        field.assigned = true;
    }

    private static ValueContainer freeze(LuaValue value) {
        return LuaValues.freeze(value).getFirst();
    }

    DataObject changes() {
        var updates = new LinkedHashMap<String, ValueContainer>();
        working.forEach((key, field) -> {
            // 表内写入不经过 _ENV.__newindex，比较本次工作副本与进入片段时的内容。
            if (!field.assigned && field.table == null) return;
            var next = freeze(field.value);
            byte[] bytes = next.toBytes();
            if (bytes == null) throw new IllegalArgumentException("无法保存 Lua 私有字段 " + key);
            if (!field.assigned && Arrays.equals(field.table, bytes)) return;
            field.assigned = false;
            field.table = field.value instanceof LuaTable ? bytes : null;
            if (field.source != null && next.current().type().equals(field.source.current().type())
                    && Arrays.equals(field.source.toBytes(), bytes)) return;
            field.source = next;
            updates.put(key, next);
        });
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(updates);
    }
}

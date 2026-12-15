package org.blackhuhu.commandsystem.util.data_object;

import org.squiddev.cobalt.*;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/** 在当前执行片段内复制普通数据表，保留 LuaString 的原始字节。 */
final class LuaData {
    private final Set<LuaTable> active = Collections.newSetFromMap(new IdentityHashMap<>());
    private int remaining = 100_000;

    static LuaValue copy(LuaValue input) {
        if (input == null) throw new IllegalArgumentException("Lua 转换返回 null");
        if (input instanceof LuaTable table) return new LuaData().table(table, 1);
        if (input.isNil() || input instanceof LuaString || input instanceof LuaBoolean || input instanceof LuaNumber) return input;
        throw new IllegalArgumentException("不支持的 Lua 数据类型 " + input.typeName());
    }

    private LuaTable table(LuaTable source, int depth) {
        if (depth > 32 || !active.add(source)) throw new IllegalArgumentException("Lua 表过深或形成环");
        LuaTable result = new LuaTable();
        try {
            LuaValue key = Constants.NIL;
            while (true) {
                Varargs entry = source.next(key);
                key = entry.first();
                if (key.isNil()) return result;
                if (key instanceof LuaTable || --remaining < 0) throw new IllegalArgumentException("非法 Lua 表键或元素过多");
                LuaValue value = entry.arg(2);
                result.rawset(copy(key), value instanceof LuaTable nested ? table(nested, depth + 1) : copy(value));
            }
        } catch (LuaError error) {
            throw new IllegalArgumentException("读取 Lua 表失败", error);
        } finally {
            active.remove(source);
        }
    }
}

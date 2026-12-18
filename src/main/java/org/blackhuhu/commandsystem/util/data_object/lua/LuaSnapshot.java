package org.blackhuhu.commandsystem.util.data_object.lua;

import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec.Limits;
import org.squiddev.cobalt.Constants;
import org.squiddev.cobalt.LuaBoolean;
import org.squiddev.cobalt.LuaError;
import org.squiddev.cobalt.LuaNumber;
import org.squiddev.cobalt.LuaString;
import org.squiddev.cobalt.LuaTable;
import org.squiddev.cobalt.LuaValue;
import org.squiddev.cobalt.Varargs;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/** 在当前 Ref 的安全执行范围内复制普通数据，不执行元方法，不创建 LuaState。 */
public final class LuaSnapshot {
    private final Limits limits;
    private final LuaValue value;

    public LuaSnapshot(LuaValue input, Limits limits) {
        this.limits = limits;
        value = new Copier().copy(input, 1);
    }

    /** 仅用于刚组合、尚未向调用方交付的内部子表。 */
    static LuaSnapshot owned(LuaValue value, Limits limits) {
        return new LuaSnapshot(limits, value);
    }

    private LuaSnapshot(Limits limits, LuaValue value) {
        this.limits = limits;
        this.value = value;
    }

    public LuaValue copy() { return value instanceof LuaTable ? new Copier().copy(value, 1) : value; }

    private final class Copier {
        private final Set<LuaTable> path = Collections.newSetFromMap(new IdentityHashMap<>());
        private int remaining = limits.elements();
        private int bytes = limits.valueBytes();

        LuaValue copy(LuaValue input, int depth) {
            if (input == null) throw new IllegalArgumentException("Lua 数据不能为 null");
            if (input instanceof LuaString text) {
                if (text.length() > bytes) throw new IllegalArgumentException("Lua 字符串超限");
                bytes -= text.length();
                return text;
            }
            if (input.isNil() || input instanceof LuaNumber || input instanceof LuaBoolean) return input;
            if (!(input instanceof LuaTable table) || table.getMetatable(null) != null)
                throw new IllegalArgumentException("需要普通 Lua 数据，收到 " + input.typeName());
            if (depth > limits.depth() || !path.add(table)) throw new IllegalArgumentException("Lua 表过深或成环");
            var result = new LuaTable();
            try {
                LuaValue key = Constants.NIL;
                while (true) {
                    Varargs pair = table.next(key);
                    key = pair.first();
                    if (key.isNil()) return result;
                    if (key instanceof LuaTable || --remaining < 0) throw new IllegalArgumentException("非法 Lua 键或元素超限");
                    result.rawset(copy(key, depth), copy(pair.arg(2), depth + 1));
                }
            } catch (LuaError error) {
                throw new IllegalArgumentException("读取 Lua 表失败", error);
            } finally {
                path.remove(table);
            }
        }
    }
}

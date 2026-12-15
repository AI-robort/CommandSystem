package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_value.LuaValues;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.util.data_object.DataObjectCodecImpl;
import org.blackhuhu.commandsystem.util.data_object.DataObjectContents;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;
import org.squiddev.cobalt.Constants;
import org.squiddev.cobalt.LuaError;
import org.squiddev.cobalt.LuaTable;
import org.squiddev.cobalt.LuaValue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 宿主边界只交换数据快照。回调函数由调用桥单独绑定，不进入业务参数。 */
final class HostValues {
    private HostValues() {}

    /** 仅在宿主没有提供绑定索引时使用内置协议。 */
    private static final class Builtins {
        static final DataObjectCodecImpl OBJECTS = DataObjectTypeRegister.builtins().create();
    }

    static DataValue freeze(Object value) {
        return value == null ? Builtins.OBJECTS.registry().fromLua(DataTypes.NULL, Constants.NIL)
                : Builtins.OBJECTS.registry().fromJava(value);
    }

    static DataObject.Builder builder() { return Builtins.OBJECTS.builder(); }

    static LuaValue toLua(Object value) {
        return toLua(value, 0);
    }

    private static LuaValue toLua(Object value, int depth) {
        if (value instanceof DataValue field) {
            if (field.isNull()) return Constants.NIL;
            return DataObjectContents.codecOf(field).orElse(Builtins.OBJECTS).registry().toLua(field);
        }
        if (value instanceof DataObject object) value = object.values();
        if (!(value instanceof Map || value instanceof List)) return LuaValues.toValue(value);
        if (depth >= 32) throw new IllegalArgumentException("宿主返回的表嵌套超过 32 层或含循环引用");
        LuaTable table = new LuaTable();
        if (value instanceof List<?> items) {
            int index = 1;
            for (Object item : items) table.rawset(index++, toLua(item, depth + 1));
        } else {
            try {
                for (var entry : ((Map<?, ?>) value).entrySet()) {
                    try {
                        table.rawset(toLua(entry.getKey(), depth + 1), toLua(entry.getValue(), depth + 1));
                    } catch (IllegalArgumentException failure) {
                        throw new IllegalArgumentException(entry.getKey() + " → Lua " + failure.getMessage(), failure);
                    }
                }
            } catch (LuaError invalidKey) {
                throw new IllegalArgumentException("宿主返回的表键无效", invalidKey);
            }
        }
        return table;
    }

    static Object fromLua(LuaValue value, Class<?> target) throws LuaError {
        Object data = LuaValues.toObject(value);
        if (data == null && !target.isPrimitive()) return null;
        if (data instanceof Boolean && target == boolean.class) return data;
        if (data instanceof Number number && (target.isPrimitive() || Number.class.isAssignableFrom(target))) {
            return number(number, target);
        }
        if (target.isInstance(data)) return data;
        // 空表在 Lua 中没有数组与映射之分，按显式形参类型决定。
        if (data instanceof List<?> list && list.isEmpty() && (target == Map.class || target == DataObject.class)) {
            data = new LinkedHashMap<>();
            if (target == Map.class) return data;
        }
        try {
            if (target == DataValue.class) return Builtins.OBJECTS.registry().fromJava(data);
            if (target == DataObject.class && data instanceof Map<?, ?>) {
                var codecs = Builtins.OBJECTS.registry();
                return codecs.toJava(codecs.fromJava(DataTypes.OBJECT, data), DataObject.class);
            }
        } catch (IllegalArgumentException failure) {
            throw LuaValues.utf8Error("无法转换宿主数据参数 " + failure.getMessage());
        }
        throw LuaValues.utf8Error("Lua 参数类型不匹配，需要 " + target.getTypeName());
    }

    private static Number number(Number number, Class<?> target) throws LuaError {
        double n = number.doubleValue();
        if (!Double.isFinite(n)) throw LuaValues.utf8Error("宿主数字参数必须有限");
        if (target == Number.class) return number;
        if (target == double.class || target == Double.class) return n;
        if (target == float.class || target == Float.class) {
            float f = (float) n;
            if (Float.isFinite(f) && (f != 0 || n == 0)) return f;
        }
        if (n == Math.rint(n) && Math.abs(n) < 0x1p53) {
            if (target == long.class || target == Long.class) return (long) n;
            if ((target == int.class || target == Integer.class) && (int) n == n) return (int) n;
            if ((target == short.class || target == Short.class) && (short) n == n) return (short) n;
            if ((target == byte.class || target == Byte.class) && (byte) n == n) return (byte) n;
        }
        throw LuaValues.utf8Error("Lua 数字不能表示为 " + target.getTypeName());
    }
}

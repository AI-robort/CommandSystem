package org.blackhuhu.commandsystem.api.sub_system.lua.lua_value;

import org.squiddev.cobalt.Constants;
import org.squiddev.cobalt.LuaBoolean;
import org.squiddev.cobalt.LuaError;
import org.squiddev.cobalt.LuaInteger;
import org.squiddev.cobalt.LuaString;
import org.squiddev.cobalt.LuaTable;
import org.squiddev.cobalt.LuaValue;
import org.squiddev.cobalt.ValueFactory;
import org.squiddev.cobalt.Varargs;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 供 {@link ValueContainer} 使用的 Cobalt 值与 Java 数据快照转换。只处理普通表，调用方应先解开运行时代理表。
 *
 * <p>映射规则（Lua → Java）：nil → null、boolean → Boolean、整数 → Long、小数 → Double、
 * string → String（<b>UTF-8 解码</b>——Cobalt 的 toString 是 Latin-1，中文经它会坏）、
 * 连续数组表（键恰为 1..n）→ List、其余表 → LinkedHashMap（键值递归转换）。
 * 函数 / 线程 / userdata 拒绝转换（抛可 pcall 捕获的 LuaError）。
 *
 * <p>映射规则（Java → Lua）：null → nil、Boolean、Byte/Short/Integer/Long（int 范围内
 * 整数存 LuaInteger，否则在安全整数范围内使用 double；超过范围须用字符串）、Float/Double、String（<b>UTF-8 bytes 构造</b>，编码
 * 铁律）、Map → hash 表、List → 数组表（递归）。其他类型抛 IllegalArgumentException。
 *
 * <p>每次转换都新建对象——转换天然是<b>深拷贝快照</b>。黑板条目存 Java 快照（跨 VM
 * 传值安全、为网络序列化铺路）依赖此性质：Lua 侧 post 后修改原表不再影响已存值。
 */
public final class LuaValues {

    private LuaValues() {
    }

    /** 表嵌套深度上限（对齐 ValueCodec）：无护栏的深/环表递归会 StackOverflowError，穿透 tick 打断整帧调度。 */
    private static final int MAX_TABLE_DEPTH = 32;

    // ---- Lua → Java ----

    /** Lua 值转 Java 值（nil 转 null；函数/线程/userdata 抛 LuaError；环/超深表抛 LuaError）。 */
    public static Object toObject(LuaValue value) throws LuaError {
        return toObject(value, 0, java.util.Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private static Object toObject(LuaValue value, int depth, Set<LuaTable> ancestors) throws LuaError {
        if (value == null || value.isNil()) {
            return null;
        }
        if (value instanceof LuaInteger integer) {
            return (long) integer.toInteger();
        }
        if (value instanceof LuaString string) {
            return decodeUtf8(string);
        }
        if (value instanceof LuaBoolean bool) {
            return bool.toBoolean();
        }
        if (value.isNumber()) {
            return value.toDouble();
        }
        if (value instanceof LuaTable table) {
            return tableToObject(table, depth, ancestors);
        }
        throw utf8Error("不可转换的 Lua 值类型: " + value.typeName());
    }

    /**
     * 表转 Java：键恰为 1..n 的连续数组表转 List，其余转 LinkedHashMap（键值递归）。
     * 递归带护栏：深度上限 {@link #MAX_TABLE_DEPTH} + 祖先集合环检测（同一表在
     * 当前递归路径上二次出现即环——{@code t.self = t} 一行即可触发无限递归，
     * SOE 是 Error，会穿透 tick 的 catch 打断整帧调度并泄漏协程归属）。
     * 祖先集合回溯移除：兄弟分支引用同一子表不算环。
     */
    private static Object tableToObject(LuaTable table, int depth, Set<LuaTable> ancestors) throws LuaError {
        if (depth >= MAX_TABLE_DEPTH) {
            throw utf8Error("表嵌套超过上限 " + MAX_TABLE_DEPTH + " 层");
        }
        if (!ancestors.add(table)) {
            throw utf8Error("表存在循环引用，不能转换");
        }
        try {
            int arrayLength = table.length();
            LinkedHashMap<LuaValue, LuaValue> entries = new LinkedHashMap<>();
            LuaValue key = Constants.NIL;
            while (true) {
                Varargs entry = table.next(key);
                LuaValue nextKey = entry.first();
                if (nextKey.isNil()) {
                    break;
                }
                entries.put(nextKey, entry.arg(2));
                key = nextKey;
            }
            if (entries.size() == arrayLength) {
                List<Object> list = new ArrayList<>(arrayLength);
                for (int i = 1; i <= arrayLength; i++) {
                    list.add(toObject(table.rawget(i), depth + 1, ancestors));
                }
                return list;
            }
            Map<Object, Object> map = new LinkedHashMap<>();
            for (Map.Entry<LuaValue, LuaValue> entry : entries.entrySet()) {
                map.put(toObject(entry.getKey(), depth + 1, ancestors),
                        toObject(entry.getValue(), depth + 1, ancestors));
            }
            return map;
        } finally {
            ancestors.remove(table); // 回溯：允许兄弟分支再次引用同一表（非环）
        }
    }

    /** UTF-8 安全的 LuaString → String（Cobalt 的 toString 是 Latin-1，中文会坏）。 */
    public static String decodeUtf8(LuaString value) {
        try (InputStream in = value.toInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("LuaString 解码失败", e);
        }
    }

    // ---- Java → Lua ----

    /** Java 值转 Lua 值（null 转 nil；不支持的类型抛 IllegalArgumentException）。 */
    public static LuaValue toValue(Object value) {
        if (value == null) {
            return Constants.NIL;
        }
        if (value instanceof Boolean bool) {
            return ValueFactory.valueOf(bool);
        }
        if (value instanceof Byte || value instanceof Short || value instanceof Integer) {
            return ValueFactory.valueOf(((Number) value).intValue());
        }
        if (value instanceof Long longValue) {
            if (longValue < -9_007_199_254_740_991L || longValue > 9_007_199_254_740_991L) {
                throw new IllegalArgumentException("long 超出 Lua 安全整数范围，请使用字符串传输: " + longValue);
            }
            return longValue.intValue() == longValue
                    ? ValueFactory.valueOf(longValue.intValue()) // int 范围内整数存 LuaInteger
                    : ValueFactory.valueOf(longValue.doubleValue()); // 超范围走 double（53 位精度）
        }
        if (value instanceof Float || value instanceof Double) {
            return ValueFactory.valueOf(((Number) value).doubleValue());
        }
        if (value instanceof String string) {
            return LuaString.valueOf(string.getBytes(StandardCharsets.UTF_8));
        }
        if (value instanceof Map<?, ?> map) {
            LuaTable table = new LuaTable();
            try {
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    table.rawset(toValue(entry.getKey()), toValue(entry.getValue()));
                }
            } catch (LuaError e) {
                throw new IllegalArgumentException("表键不可为 null", e);
            }
            return table;
        }
        if (value instanceof List<?> list) {
            LuaTable table = new LuaTable();
            for (int i = 0; i < list.size(); i++) {
                table.rawset(i + 1, toValue(list.get(i)));
            }
            return table;
        }
        throw new IllegalArgumentException("不可转换的 Java 值类型: " + value.getClass().getName());
    }

    // ---- static 工具 ----

    /** 构造 UTF-8 中文消息的 Lua 错误（Cobalt valueOf(String) 是 Latin-1 截断，禁用）。 */
    public static LuaError utf8Error(String message) {
        return new LuaError(LuaString.valueOf(message.getBytes(StandardCharsets.UTF_8)));
    }
}

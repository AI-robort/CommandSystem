package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.util.data_object.DataCodecRegistryImpl;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;
import org.squiddev.cobalt.*;

import java.util.*;

import static org.blackhuhu.commandsystem.auto_register.data_object_type_register.BuiltinCodecs.*;

/** Lua 动态值按实际类型进入既有协议。空表默认作映射，带数字键的表须为连续列表。 */
final class LuaValues {
    private final DataCodecRegistryImpl codecs;

    LuaValues(DataCodecRegistryImpl codecs) { this.codecs = codecs; }

    static String name(LuaValue key) throws LuaError {
        if (!(key instanceof LuaString)) throw error("Lua 字段需要字符串键");
        return text(luaBytes(key));
    }

    static LuaError error(String message) { return new LuaError(ValueFactory.valueOf(utf8(message))); }

    /** Cobalt 把 Lua 字节逐个映射为字符并追加栈。只在 Java 诊断出口还原 UTF-8，保留非文本错误。 */
    static String diagnostic(Throwable failure) {
        String message = failure.getMessage();
        if (!(failure instanceof LuaError || failure instanceof org.squiddev.cobalt.compiler.CompileException)
                || message == null || !java.nio.charset.StandardCharsets.ISO_8859_1.newEncoder().canEncode(message)) {
            return message;
        }
        try {
            return text(message.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
        } catch (IllegalArgumentException binary) {
            return message;
        }
    }

    public DataValue freeze(LuaValue value) {
        var type = switch (value.type()) {
            case Constants.TNIL -> DataTypes.NULL;
            case Constants.TBOOLEAN -> DataTypes.BOOLEAN;
            case Constants.TSTRING -> DataTypes.STRING;
            case Constants.TNUMBER -> {
                double n = value.toDouble();
                yield n == Math.rint(n) && n >= -0x1p63 && n < 0x1p63 ? DataTypes.LONG : DataTypes.DOUBLE;
            }
            case Constants.TTABLE -> {
                LuaTable table = (LuaTable) value;
                if (table.getMetatable(null) != null) throw new IllegalArgumentException("带元表的 Lua 值不能存入业务数据");
                yield table.rawget(1).isNil() ? DataTypes.OBJECT : DataTypes.LIST;
            }
            default -> throw new IllegalArgumentException("无法交换 Lua 值 " + value.typeName());
        };
        return codecs.fromLua(type, value).orElseThrow(() -> new IllegalArgumentException("未登记 Lua 类型 " + type));
    }

    public LuaValue thaw(DataValue value) {
        return codecs.toLua(value).orElseThrow(() -> new IllegalArgumentException("未登记 Lua 类型 " + value.type()));
    }

    /** 按表身份追踪当前字段的原始投影，列表排序时隐藏字段仍跟随各自的子表。 */
    final class Table {
        final LuaTable value;
        final DataValue original;
        private final Map<LuaTable, DataValue> sources = new IdentityHashMap<>();

        Table(LuaTable value, DataValue original) {
            this.value = value;
            this.original = original;
            track(value, original);
        }

        private void track(LuaTable table, DataValue source) {
            if (sources.putIfAbsent(table, source) != null) return;
            if (DataTypes.OBJECT.equals(source.type())) {
                codecs.toJava(source, DataObject.class).values().forEach((key, field) -> {
                    if (table.rawget(ValueFactory.valueOf(utf8(key))) instanceof LuaTable nested) track(nested, field);
                });
            } else if (DataTypes.LIST.equals(source.type())) {
                var items = codecs.toJava(source, List.class);
                for (int i = 0; i < items.size(); i++) {
                    if (table.rawget(i + 1) instanceof LuaTable nested) track(nested, (DataValue) items.get(i));
                }
            }
        }

        DataValue snapshot() { return codecs.mergeLuaTable(value, sources); }
    }

    List<DataValue> freeze(Varargs values) {
        var result = new ArrayList<DataValue>(values.count());
        for (int i = 1; i <= values.count(); i++) result.add(freeze(values.arg(i)));
        return List.copyOf(result);
    }

    void checkArguments(List<DataValue> values) {
        for (var value : values) {
            if (!codecs.hasLua(value.type())) throw new IllegalArgumentException("未登记 Lua 类型 " + value.type());
        }
    }

    Varargs thaw(List<DataValue> values) {
        LuaValue[] result = new LuaValue[values.size()];
        for (int i = 0; i < result.length; ++i) result[i] = thaw(values.get(i));
        return ValueFactory.varargsOf(result);
    }

    /** 对象修订标识不属于 Lua 业务内容。表的快照按字段递归比对。 */
    public boolean same(DataValue a, DataValue b) {
        if (a == null || !a.type().equals(b.type())) return false;
        if (a == b) return true;
        if (a.type().equals(DataTypes.OBJECT)) {
            var left = codecs.toJava(a, DataObject.class).values();
            var right = codecs.toJava(b, DataObject.class).values();
            return left.size() == right.size() && right.entrySet().stream().allMatch(e -> same(left.get(e.getKey()), e.getValue()));
        }
        if (a.type().equals(DataTypes.LIST)) {
            var left = codecs.toJava(a, List.class);
            var right = codecs.toJava(b, List.class);
            if (left.size() != right.size()) return false;
            for (int i = 0; i < left.size(); ++i) if (!same((DataValue) left.get(i), (DataValue) right.get(i))) return false;
            return true;
        }
        return a.equals(b);
    }
}

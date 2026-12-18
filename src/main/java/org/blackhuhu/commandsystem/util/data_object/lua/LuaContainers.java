package org.blackhuhu.commandsystem.util.data_object.lua;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.Value;
import org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs;
import org.blackhuhu.commandsystem.util.data_object.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.util.data_object.codec.ValueNode;
import org.squiddev.cobalt.Constants;
import org.squiddev.cobalt.LuaBoolean;
import org.squiddev.cobalt.LuaError;
import org.squiddev.cobalt.LuaInteger;
import org.squiddev.cobalt.LuaNumber;
import org.squiddev.cobalt.LuaString;
import org.squiddev.cobalt.LuaTable;
import org.squiddev.cobalt.LuaValue;
import org.squiddev.cobalt.Varargs;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.BiConsumer;

import static org.blackhuhu.commandsystem.util.data_object.DataTypes.*;

/** 只处理对象和从 1 开始的连续列表。标量由各自的 Lua 编解码器负责。 */
public final class LuaContainers {
    private final DataObjectCodec codec;
    private int remaining;
    private BiConsumer<ValueNode, LuaSnapshot> publish;

    public LuaContainers(DataObjectCodec codec) { this.codec = codec; }

    public Object read(DataType type, LuaValue value) {
        if (!(value instanceof LuaTable table)) throw new IllegalArgumentException("需要 Lua 表 " + type);
        var fields = new LinkedHashMap<String, Value>();
        var items = new ArrayList<Value>();
        try {
            LuaValue key = Constants.NIL;
            int count = 0;
            while (true) {
                Varargs entry = table.next(key);
                key = entry.first();
                if (key.isNil()) break;
                count++;
                if (LIST.equals(type)) {
                    if (!(key instanceof LuaInteger) || key.toInteger() < 1) throw new IllegalArgumentException("列表下标非法");
                } else {
                    if (!(key instanceof LuaString text)) throw new IllegalArgumentException("对象键必须为字符串");
                    String name = BuiltinCodecs.text(BuiltinCodecs.luaBytes(text));
                    fields.put(name, element(entry.arg(2)));
                }
            }
            if (OBJECT.equals(type)) return codec.fromMap(fields);
            for (int i = 1; i <= count; i++) {
                var item = table.rawget(i);
                if (item.isNil()) throw new IllegalArgumentException("列表下标不连续 " + i);
                items.add(element(item));
            }
            return List.copyOf(items);
        } catch (LuaError error) {
            throw new IllegalArgumentException("读取 Lua 表失败", error);
        }
    }

    private Value element(LuaValue value) {
        DataType type = switch (value) {
            case LuaBoolean ignored -> BOOLEAN;
            case LuaInteger ignored -> LONG;
            case LuaNumber ignored -> DOUBLE;
            case LuaString ignored -> STRING;
            case LuaTable table -> table.rawget(1).isNil() ? OBJECT : LIST;
            default -> throw new IllegalArgumentException("无法推断 Lua 类型 " + value.typeName());
        };
        return codec.fromLua(type, value);
    }

    public LuaValue write(Object structure, BiConsumer<ValueNode, LuaSnapshot> publish) {
        this.publish = publish;
        remaining = codec.limits().elements();
        return write(structure, 1);
    }

    private LuaValue write(Object structure, int depth) {
        if (depth > codec.limits().depth()) throw new IllegalArgumentException("Lua 表过深或存在循环引用");
        var table = new LuaTable();
        if (structure instanceof DataObject object) {
            object.values().forEach((key, field) -> {
                if (codec.canEncode(field)) {
                    try {
                        table.rawset(LuaString.valueOf(BuiltinCodecs.utf8(key)), convert(field, key, depth));
                    } catch (LuaError error) {
                        throw new IllegalArgumentException("无法写入 Lua 字段 " + key, error);
                    }
                }
            });
        } else {
            int index = 1;
            for (Object item : (List<?>) structure) {
                table.rawset(index, convert((Value) item, "[" + index + "]", depth));
                index++;
            }
        }
        return table;
    }

    private LuaValue convert(Value value, String path, int depth) {
        try {
            if (--remaining < 0) throw new IllegalArgumentException("Lua 表元素超限");
            if (OBJECT.equals(value.type()) || LIST.equals(value.type())) {
                var source = ValueNode.source(value);
                var table = write(source.structure(), depth + 1);
                publish.accept(source, LuaSnapshot.owned(table, codec.limits()));
                return table;
            }
            return codec.toLua(value);
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException(path + " → Lua " + error.getMessage(), error);
        }
    }
}

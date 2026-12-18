package org.blackhuhu.commandsystem.util.data_object.lua;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.auto_register.data_object_type_register.BuiltinCodecs;
import org.blackhuhu.commandsystem.util.data_object.codec.DataCodecRegistry;
import org.squiddev.cobalt.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

import static org.blackhuhu.commandsystem.util.data_object.DataTypes.*;

/** 只处理对象和从 1 开始的连续列表。标量由各自的 Lua 编解码器负责。 */
public final class LuaContainers {
    private final DataCodecRegistry registry;

    public LuaContainers(DataCodecRegistry registry) { this.registry = registry; }

    public Object read(DataType type, LuaValue value) {
        if (!(value instanceof LuaTable table)) throw new IllegalArgumentException("需要 Lua 表 " + type);
        var fields = new LinkedHashMap<String, DataValue>();
        var items = new ArrayList<DataValue>();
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
            if (OBJECT.equals(type)) return registry.codec().fromMap(fields);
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

    private DataValue element(LuaValue value) {
        DataType type = switch (value) {
            case LuaBoolean ignored -> BOOLEAN;
            case LuaInteger ignored -> LONG;
            case LuaNumber ignored -> DOUBLE;
            case LuaString ignored -> STRING;
            case LuaTable table -> table.rawget(1).isNil() ? OBJECT : LIST;
            default -> throw new IllegalArgumentException("无法推断 Lua 类型 " + value.typeName());
        };
        return registry.fromLua(type, value);
    }

    public LuaValue write(Object structure) {
        var table = new LuaTable();
        if (structure instanceof DataObject object) {
            object.values().forEach((key, field) -> {
                if (field instanceof DataValue data) {
                    try {
                        table.rawset(LuaString.valueOf(BuiltinCodecs.utf8(key)), convert(data, key));
                    } catch (LuaError error) {
                        throw new IllegalArgumentException("无法写入 Lua 字段 " + key, error);
                    }
                }
            });
        } else {
            int index = 1;
            for (Object item : (List<?>) structure) {
                table.rawset(index, convert((DataValue) item, "[" + index + "]"));
                index++;
            }
        }
        return table;
    }

    private LuaValue convert(DataValue value, String path) {
        try {
            return registry.ownerOf(value).toLua(value);
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException(path + " → Lua " + error.getMessage(), error);
        }
    }
}

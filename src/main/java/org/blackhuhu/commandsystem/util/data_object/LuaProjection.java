package org.blackhuhu.commandsystem.util.data_object;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.squiddev.cobalt.Constants;
import org.squiddev.cobalt.LuaError;
import org.squiddev.cobalt.LuaString;
import org.squiddev.cobalt.LuaTable;
import org.squiddev.cobalt.LuaValue;
import org.squiddev.cobalt.function.LibFunction;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.blackhuhu.commandsystem.auto_register.data_object_type_register.BuiltinCodecs.luaBytes;
import static org.blackhuhu.commandsystem.auto_register.data_object_type_register.BuiltinCodecs.text;
import static org.blackhuhu.commandsystem.auto_register.data_object_type_register.BuiltinCodecs.utf8;
import static org.squiddev.cobalt.Constants.NIL;
import static org.squiddev.cobalt.ValueFactory.userdataOf;
import static org.squiddev.cobalt.ValueFactory.valueOf;
import static org.squiddev.cobalt.ValueFactory.varargsOf;

/** 每次投影都创建当前帧私有的 Lua 数据。这里不保存 Lua 表、视图或状态。 */
final class LuaProjection {
    private final DataCodecRegistryImpl registry;

    LuaProjection(DataCodecRegistryImpl registry) {
        this.registry = registry;
    }

    LuaValue table(DataObject object) {
        LuaTable result = new LuaTable();
        object.values().forEach((key, field) -> {
            LuaValue value = registry.toLua(field).orElse(NIL);
            if (!value.isNil()) result.rawsetImpl(valueOf(utf8(key)), value);
        });
        return result;
    }

    LuaValue list(List<DataValue> fields) {
        LuaTable result = new LuaTable(fields.size(), 0);
        int index = 1;
        for (DataValue field : fields) {
            LuaValue value = registry.toLua(field).orElse(NIL);
            if (!value.isNil()) result.rawset(index, value);
            index++;
        }
        return result;
    }

    LuaValue view(DataObject object) {
        Map<String, DataValue> fields = object.values();
        Map<String, LuaValue> cache = new HashMap<>();
        LuaTable meta = new LuaTable();
        meta.rawsetImpl(Constants.METATABLE, Constants.FALSE);
        meta.rawsetImpl(Constants.NEWINDEX, LibFunction.create((LibFunction.ThreeArg) (state, self, key, value) -> {
            throw new LuaError("DataObject view is read-only");
        }));
        meta.rawsetImpl(Constants.INDEX, LibFunction.create((LibFunction.TwoArg) (state, self, key) -> {
            if (!(key instanceof LuaString name) || name.length() > registry.codec().limits().keyBytes()) return NIL;
            String field;
            try {
                field = text(luaBytes(name));
            } catch (IllegalArgumentException invalidUtf8) {
                return NIL;
            }
            return read(fields, cache, field);
        }));
        meta.rawsetImpl(Constants.PAIRS, LibFunction.createV((state, args) -> {
            var keys = fields.keySet().iterator();
            var next = LibFunction.createV((vm, ignored) -> {
                while (keys.hasNext()) {
                    String key = keys.next();
                    LuaValue value = read(fields, cache, key);
                    if (!value.isNil()) return varargsOf(valueOf(utf8(key)), value);
                }
                return NIL;
            });
            return varargsOf(next, args.first(), NIL);
        }));
        return userdataOf(new Object(), meta);
    }

    private LuaValue read(Map<String, DataValue> fields, Map<String, LuaValue> cache, String key) throws LuaError {
        DataValue field = fields.get(key);
        if (field == null) return NIL;
        try {
            return cache.computeIfAbsent(key, ignored -> DataTypes.OBJECT.equals(field.type())
                    ? view(registry.object(field)) : registry.toLua(field).orElse(NIL));
        } catch (IllegalArgumentException failure) {
            throw new LuaError(valueOf(utf8("读取字段 " + key + " 失败: " + failure.getMessage())));
        }
    }

    DataValue fromTable(DataType type, LuaValue value) {
        if (!(value instanceof LuaTable table) || !(DataTypes.OBJECT.equals(type) || DataTypes.LIST.equals(type))) {
            throw new IllegalArgumentException("容器转换需要 Lua 表和对象或列表类型");
        }
        try {
            return registry.fromJava(type, new Reader(Map.of()).container(table, type, 1));
        } catch (LuaError e) {
            throw new IllegalArgumentException("无法遍历 Lua 表", e);
        }
    }

    DataValue merge(LuaTable table, Map<LuaTable, DataValue> sources) {
        try {
            Object result = new Reader(sources).container(table, null, 1);
            return registry.fromJava(result);
        } catch (LuaError e) {
            throw new IllegalArgumentException("无法遍历 Lua 表", e);
        }
    }

    /** 只读原始键值，不调用用户的 __pairs、__len 或 __index。整棵树共享一次额度。 */
    private final class Reader {
        private final DataObjectCodec.Limits limits = registry.codec().limits();
        private final IdentityHashMap<LuaTable, Boolean> active = new IdentityHashMap<>();
        private final Map<LuaTable, DataValue> sources;
        private int remaining = limits.elements();
        private int remainingBytes = limits.objectBytes();

        Reader(Map<LuaTable, DataValue> sources) { this.sources = sources; }

        private boolean custom(DataType type) {
            return !DataTypes.structural(type) && !DataTypes.BOOLEAN.equals(type) && !DataTypes.STRING.equals(type)
                    && !DataTypes.LONG.equals(type) && !DataTypes.DOUBLE.equals(type);
        }

        private boolean invisible(DataValue field) {
            return field.isNull() || !registry.hasLua(field.type())
                    || custom(field.type()) && registry.toLua(field).orElseThrow().isNil();
        }

        /** 重复引用同一 Lua 字符串时，展开前就限制复制出的总字节数。 */
        private void consumeBytes(int count) {
            if (count > remainingBytes) throw new IllegalArgumentException("Lua 表内容超出字节限额");
            remainingBytes -= count;
        }

        Object container(LuaTable table, DataType expected, int depth) throws LuaError {
            if (depth > limits.depth()) throw new IllegalArgumentException("Lua 表嵌套过深");
            if (active.put(table, Boolean.TRUE) != null) throw new IllegalArgumentException("Lua 表循环引用");
            try {
                var pair = table.next(NIL);
                // 仅原表沿用旧类型和不可见字段。脚本替换整个子表时不从旧路径拷贝数据。
                DataValue source = sources.get(table);
                boolean wasList = source != null && DataTypes.LIST.equals(source.type());
                boolean wasObject = source != null && DataTypes.OBJECT.equals(source.type());
                if (source != null && !wasList && !wasObject) return registry.fromLua(source.type(), table).orElseThrow();
                boolean list = expected == null ? (pair.first().isNil() ? wasList : pair.first().type() == Constants.TNUMBER)
                        : DataTypes.LIST.equals(expected);
                if (list && wasObject && registry.object(source).values().values().stream().anyMatch(this::invisible)
                        || !list && wasList && registry.list(source).stream().anyMatch(this::invisible)) {
                    throw new IllegalArgumentException("改变表类型会丢失不可见字段，请显式替换整个表");
                }
                if (list) {
                    int size = 0;
                    int maxIndex = 0;
                    for (; !pair.first().isNil(); pair = table.next(pair.first())) {
                        if (--remaining < 0) throw new IllegalArgumentException("Lua 列表元素超限");
                        LuaValue key = pair.first();
                        if (key.type() != Constants.TNUMBER) throw new IllegalArgumentException("Lua 列表需要数字键");
                        double index = key.toDouble();
                        if (index < 1 || index > limits.elements() || index != Math.rint(index)) {
                            throw new IllegalArgumentException("Lua 列表必须使用连续的正整数键");
                        }
                        maxIndex = Math.max(maxIndex, (int) index);
                        size++;
                    }
                    // 原列表中 Lua 看不见的槽位（含末尾的 nil）仍占用原下标。禁止新增空洞。
                    var previous = wasList ? registry.list(source) : List.<DataValue>of();
                    for (int i = previous.size(); i > maxIndex; i--) {
                        if (invisible(previous.get(i - 1))) { maxIndex = i; break; }
                    }
                    if (maxIndex - size > previous.size()) throw new IllegalArgumentException("Lua 列表不能有空洞");
                    List<Object> result = new ArrayList<>(size);
                    for (int i = 0; i < maxIndex; i++) {
                        DataValue old = i < previous.size() ? previous.get(i) : null;
                        LuaValue item = table.rawget(i + 1);
                        if (item.isNil()) {
                            if (old == null || !invisible(old)) throw new IllegalArgumentException("Lua 列表不能有空洞");
                            if (--remaining < 0) throw new IllegalArgumentException("Lua 列表元素超限");
                            result.add(old);
                        } else result.add(element(item, old, depth));
                    }
                    return wasList && result.equals(previous) ? source : result;
                }
                var previous = wasObject ? registry.object(source).values() : Map.<String, DataValue>of();
                Map<String, Object> result = new LinkedHashMap<>();
                for (var entry : previous.entrySet()) {
                    if (!table.rawget(valueOf(utf8(entry.getKey()))).isNil()) {
                        result.put(entry.getKey(), entry.getValue());
                    } else if (invisible(entry.getValue())) {
                        if (--remaining < 0) throw new IllegalArgumentException("Lua 对象字段超限");
                        result.put(entry.getKey(), entry.getValue());
                    }
                }
                for (; !pair.first().isNil(); pair = table.next(pair.first())) {
                    if (--remaining < 0) throw new IllegalArgumentException("Lua 对象字段超限");
                    if (!(pair.first() instanceof LuaString key) || key.length() == 0 || key.length() > limits.keyBytes()) {
                        throw new IllegalArgumentException("Lua 对象需要有效的字符串键");
                    }
                    consumeBytes(key.length());
                    String name = text(luaBytes(key));
                    result.put(name, element(pair.arg(2), previous.get(name), depth));
                    if (result.size() > limits.fields()) throw new IllegalArgumentException("Lua 对象字段超限");
                }
                return wasObject && result.equals(previous) ? source : result;
            } finally {
                active.remove(table);
            }
        }

        private Object element(LuaValue value, DataValue previous, int depth) throws LuaError {
            if (value instanceof LuaTable table) return container(table, null, depth + 1);
            if (previous != null && DataTypes.DOUBLE.equals(previous.type()) && value.type() == Constants.TNUMBER) {
                // Cobalt 可能将 -0.0 和整数值的 double 投影成整数。未改变的数值沿用原始字节。
                double old = registry.toLua(previous).orElseThrow().toDouble();
                double current = value.toDouble();
                if (old == current || Double.isNaN(old) && Double.isNaN(current)) return previous;
                return registry.fromLua(DataTypes.DOUBLE, value).orElseThrow();
            }
            if (previous != null && custom(previous.type()) && registry.hasLua(previous.type())) {
                var projected = registry.toLua(previous).orElseThrow();
                if (projected.equals(value)) return previous;
                if (projected.type() == value.type()) return registry.fromLua(previous.type(), value).orElseThrow();
            }
            DataType type = switch (value.type()) {
                case Constants.TBOOLEAN -> DataTypes.BOOLEAN;
                case Constants.TSTRING -> {
                    int length = ((LuaString) value).length();
                    if (length > limits.valueBytes()) throw new IllegalArgumentException("Lua 字符串超限");
                    consumeBytes(length);
                    yield DataTypes.STRING;
                }
                case Constants.TNUMBER -> {
                    double n = value.toDouble();
                    yield n == Math.rint(n) && n >= -0x1p63 && n < 0x1p63 ? DataTypes.LONG : DataTypes.DOUBLE;
                }
                default -> throw new IllegalArgumentException("不支持的 Lua 表元素类型 " + value.typeName());
            };
            return registry.fromLua(type, value).orElseThrow(() -> new IllegalArgumentException("缺少 Lua 转换器 " + type));
        }
    }
}

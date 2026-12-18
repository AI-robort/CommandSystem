package org.blackhuhu.commandsystem.util.data_object;

import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.util.data_object.binary.BinarySnapshot;
import org.blackhuhu.commandsystem.util.data_object.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.util.data_object.lua.LuaSnapshot;
import org.blackhuhu.commandsystem.util.infrastructure.ProducerStamp;
import org.squiddev.cobalt.LuaValue;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** 字段内容在构建时固定。Lua 和二进制缓存只在首次成功转换时填充。 */
public final class DataValue implements org.blackhuhu.commandsystem.api.data.DataValue {
    private final DataCodecRegistry registry;
    private final DataType type;
    private final Stamp stamp = ProducerStamp.createSnapshot();
    private final Object source;
    private volatile BinarySnapshot binary;
    private volatile LuaSnapshot lua;

    public DataValue(DataCodecRegistry registry, DataType type, Object structure, BinarySnapshot bytes, LuaSnapshot lua) {
        this.registry = Objects.requireNonNull(registry);
        this.type = Objects.requireNonNull(type);
        if (DataTypes.OBJECT.equals(type)) {
            if (!(structure instanceof DataObject object)) throw new IllegalArgumentException("需要子对象");
            source = object;
        } else if (DataTypes.LIST.equals(type)) {
            if (!(structure instanceof List<?> list)) throw new IllegalArgumentException("需要列表");
            source = list.stream().map(item -> {
                if (!(item instanceof org.blackhuhu.commandsystem.api.data.DataValue field))
                    throw new IllegalArgumentException("列表元素必须为 DataValue");
                return DataObjectContents.snapshot(registry, field);
            }).toList();
        } else {
            if (structure != null) throw new IllegalArgumentException("普通字段不能持有原始 Java 对象");
            source = bytes != null ? bytes : Objects.requireNonNull(lua);
        }
        this.binary = bytes;
        this.lua = lua;
    }

    public DataCodecRegistry registry() { return registry; }
    @Override public DataType type() { return type; }
    @Override public Stamp stamp() { return stamp; }
    @Override public boolean isNull() { return DataTypes.NULL.equals(type); }

    Object dataVersion() {
        return source instanceof DataObject object ? object.revision() : stamp.value();
    }

    @Override public Optional<Stamp> snapshotStamp(Form form) {
        boolean ready = switch (form) {
            case BINARY -> binary != null;
            case LUA -> lua != null;
        };
        return ready ? Optional.of(stamp) : Optional.empty();
    }

    private boolean container() { return source instanceof DataObject || source instanceof List<?>; }

    public Object javaValue() {
        return container() ? source : registry.decodeJava(type, bytes());
    }

    public LuaValue luaValue() {
        var snapshot = lua;
        if (snapshot == null) snapshot = loadLua();
        return snapshot.copy();
    }

    private synchronized LuaSnapshot loadLua() {
        if (lua == null) {
            LuaValue value = container() ? registry.structureToLua(source) : registry.decodeLua(type, bytes());
            lua = new LuaSnapshot(value, registry.codec().limits());
        }
        return lua;
    }

    @Override public byte[] bytes() {
        var snapshot = binary;
        if (snapshot == null) snapshot = loadBinary();
        return snapshot.copy();
    }

    private synchronized BinarySnapshot loadBinary() {
        if (binary == null) {
            binary = container() ? registry.encodeStructure(type, source) : registry.encodeLua(type, lua.copy());
        }
        return binary;
    }

    // 比较只看构建时的内容，预热缓存不会改变相等性或哈希值。
    @Override public boolean equals(Object other) {
        return this == other || other instanceof DataValue field && type.equals(field.type) && source.equals(field.source);
    }

    @Override public int hashCode() { return 31 * type.hashCode() + source.hashCode(); }
}

package org.blackhuhu.commandsystem.util.data_object;

import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.util.data_object.binary.BinarySnapshot;
import org.blackhuhu.commandsystem.util.data_object.lua.LuaSnapshot;
import org.blackhuhu.commandsystem.util.infrastructure.ProducerStamp;

import java.util.List;
import java.util.Objects;

/** 类型固定。内容和戳通过同一次引用替换对读者可见。 */
public final class DataValue implements org.blackhuhu.commandsystem.api.data.DataValue {
    private record State(Object content, Stamp stamp) {}

    private final DataType type;
    private volatile State state;

    public DataValue(DataType type, Object content) {
        this.type = Objects.requireNonNull(type);
        if (DataTypes.OBJECT.equals(type)) {
            if (!(content instanceof DataObject)) throw new IllegalArgumentException("需要子对象");
        } else if (DataTypes.LIST.equals(type)) {
            if (!(content instanceof List<?> list)) throw new IllegalArgumentException("需要列表");
            for (Object item : list) {
                if (!(item instanceof DataValue)) throw new IllegalArgumentException("列表元素必须为数据字段");
            }
            content = List.copyOf(list);
        } else if (!(content instanceof BinarySnapshot || content instanceof LuaSnapshot)) {
            throw new IllegalArgumentException("需要二进制或 Lua 快照");
        }
        state = new State(content, ProducerStamp.createSnapshot());
    }

    @Override public DataType type() { return type; }
    @Override public boolean isNull() { return DataTypes.NULL.equals(type); }
    @Override public Stamp stamp() { return state.stamp(); }
    public Object content() { return state.content(); }

    /** 只接收同一协议类型的字段已经校验过的完整内容。 */
    synchronized void replace(Object content) {
        state = new State(content, ProducerStamp.createSnapshot());
    }

    @Override public boolean equals(Object other) {
        return this == other || other instanceof DataValue field
                && type.equals(field.type) && content().equals(field.content());
    }

    @Override public int hashCode() { return 31 * type.hashCode() + content().hashCode(); }
}

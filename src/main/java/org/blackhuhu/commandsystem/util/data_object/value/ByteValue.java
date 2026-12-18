package org.blackhuhu.commandsystem.util.data_object.value;

import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.util.data_object.ValueNode;
import org.blackhuhu.commandsystem.util.data_object.snapshot.BinarySnapshot;

import java.util.Objects;

/** 字节快照只通过副本交付。结构化字段另保留已解析的子对象或列表。 */
public final class ByteValue extends ValueNode implements org.blackhuhu.commandsystem.api.data.ByteValue {
    private volatile BinarySnapshot bytes;
    private final Object parsed;

    public ByteValue(ValueNode source, DataType type, BinarySnapshot bytes, Object parsed) {
        super(source, Objects.requireNonNull(type));
        this.bytes = Objects.requireNonNull(bytes);
        this.parsed = parsed;
    }

    @Override public byte[] value() { return bytes.copy(); }

    public BinarySnapshot snapshot() { return bytes; }

    @Override protected void refreshContainer(ValueNode next) { bytes = ((ByteValue) next).bytes; }

    @Override protected Object original() { return parsed == null ? bytes : parsed; }
}

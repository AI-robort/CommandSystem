package org.blackhuhu.commandsystem.util.data_object;

import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.data.codec.JavaDataCodec;

import java.util.Arrays;
import java.util.function.Supplier;

/** 字节与 Java 快照分别延迟发布。 */
final class DataValueImpl implements DataValue {
    private record Snapshot(Object owner, Object value) {}

    private final DataType type;
    private final int byteLimit;
    private final Supplier<byte[]> encoder;
    private volatile Snapshot snapshot;
    private volatile byte[] bytes;

    DataValueImpl(DataType type, int limit, byte[] bytes, Object owner, Object value, Supplier<byte[]> encoder) {
        this.type = type;
        this.byteLimit = limit;
        this.encoder = encoder;
        if (value != null) snapshot = new Snapshot(owner, value);
        if (bytes != null) this.bytes = copy(bytes);
    }

    @Override public DataType type() { return type; }
    @Override public boolean isNull() { return DataTypes.NULL.equals(type); }

    private byte[] copy(byte[] data) {
        if (data == null || data.length > byteLimit) throw new IllegalArgumentException("字段编码为空或超限 " + type);
        return data.clone();
    }

    private byte[] payload() {
        byte[] current = bytes;
        if (current == null) {
            synchronized (this) {
                current = bytes;
                if (current == null) bytes = current = copy(encoder.get());
            }
        }
        return current;
    }

    @Override public byte[] bytes() { return payload().clone(); }

    Object cached(Object owner) {
        Snapshot held = snapshot;
        return held != null && held.owner == owner ? held.value : null;
    }

    <T> T read(Object binding, JavaDataCodec.Snapshotting<T> codec) {
        Object value = cached(binding);
        if (value == null) {
            synchronized (this) {
                value = cached(binding);
                if (value == null) {
                    value = codec.copy(codec.decodeJava(bytes()));
                    if (value == null) throw new IllegalArgumentException("解码器未返回快照 " + type);
                    // 其他端或其他编解码器只使用原始字节，不能覆盖来源快照。
                    if (snapshot == null) snapshot = new Snapshot(binding, value);
                }
            }
        }
        return codec.copy(codec.javaType().cast(value));
    }

    @Override public boolean equals(Object other) {
        return this == other || other instanceof DataValueImpl v && type.equals(v.type)
                && Arrays.equals(payload(), v.payload());
    }

    @Override public int hashCode() { return 31 * type.hashCode() + Arrays.hashCode(payload()); }
}

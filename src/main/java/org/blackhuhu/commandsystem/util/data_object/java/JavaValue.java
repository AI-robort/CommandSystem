package org.blackhuhu.commandsystem.util.data_object.java;

import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.codec.JavaDataCodec;
import org.blackhuhu.commandsystem.util.data_object.DataObject;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;
import org.blackhuhu.commandsystem.util.data_object.binary.BinarySnapshot;
import org.blackhuhu.commandsystem.util.data_object.codec.ValueNode;

import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/** 原始引用按身份保存。解码结果只有在可以安全复制时才缓存。 */
public final class JavaValue<T> extends ValueNode implements org.blackhuhu.commandsystem.api.data.JavaValue<T> {
    private final T reference;
    private final Supplier<T> copy;

    public JavaValue(T reference) {
        this(null, null, reference, null);
    }

    private JavaValue(ValueNode source, DataType type, T reference, Supplier<T> copy) {
        super(source, type);
        if (reference == null && copy == null) throw new IllegalArgumentException("Java 引用不能为空");
        this.reference = reference;
        this.copy = copy;
    }

    public static JavaValue<?> container(ValueNode source, DataType type, Object content) {
        if (DataTypes.OBJECT.equals(type) && content instanceof DataObject object)
            return new JavaValue<>(source, type, object, null);
        if (DataTypes.LIST.equals(type) && content instanceof List<?> list)
            return new JavaValue<>(source, type, List.copyOf(list), null);
        throw new IllegalArgumentException("容器类型不符 " + type);
    }

    public static <T> JavaValue<T> decode(ValueNode source, BinarySnapshot bytes, JavaDataCodec<T> codec) {
        Supplier<T> read = () -> Objects.requireNonNull(codec.javaType().cast(codec.decodeJava(bytes.copy())));
        if (codec instanceof JavaDataCodec.Snapshotting<T> snapshot) {
            T stored = snapshot.copy(read.get());
            return new JavaValue<>(source, source.type(), null, () -> snapshot.copy(stored));
        }
        // 不知道如何复制的业务对象不能让一次读取改动下一次读取的结果。
        return new JavaValue<>(source, source.type(), null, read);
    }

    @Override public T value() { return copy == null ? reference : copy.get(); }

    @Override protected Object original() { return reference; }
}

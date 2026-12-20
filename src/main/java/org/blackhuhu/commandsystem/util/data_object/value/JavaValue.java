package org.blackhuhu.commandsystem.util.data_object.value;

import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.data.codec.JavaDataCodec;
import org.blackhuhu.commandsystem.util.data_object.DataObject;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;
import org.blackhuhu.commandsystem.util.data_object.ValueNode;
import org.blackhuhu.commandsystem.util.data_object.snapshot.BinarySnapshot;

import java.util.List;
import java.util.Objects;

/** 原始引用按身份保存。解码结果只有在可以安全复制时才缓存。 */
public final class JavaValue<T> extends ValueNode implements org.blackhuhu.commandsystem.api.data.JavaValue<T> {
    private volatile T reference;
    private final T snapshot;

    public JavaValue(T reference) {
        this(null, null, reference, null);
    }

    private JavaValue(ValueNode source, DataType type, T reference, T snapshot) {
        super(source, type);
        if (reference == null) throw new IllegalArgumentException("Java 引用不能为空");
        this.reference = reference;
        this.snapshot = snapshot;
    }

    /** 显式导入只记录协议类型和 Java 数据。数组与调用方隔离，不调用任何编解码器。 */
    public static JavaValue<?> typed(DataType type, Object value) {
        return new JavaValue<>(null, Objects.requireNonNull(type), value instanceof byte[] b ? b.clone() : value, null);
    }

    public static JavaValue<?> container(ValueNode source, DataType type, Object content) {
        if (DataTypes.OBJECT.equals(type) && content instanceof DataObject object)
            return new JavaValue<>(source, type, object, null);
        if (DataTypes.LIST.equals(type) && content instanceof List<?> list) {
            for (Object item : list) {
                if (!(item instanceof ValueContainer field)
                        || ValueNode.source(field.current()).type() == null)
                    throw new IllegalArgumentException("列表元素须为具有协议类型的字段容器");
            }
            return new JavaValue<>(source, type, List.copyOf(list), null);
        }
        throw new IllegalArgumentException("容器类型不符 " + type);
    }

    public static <T> JavaValue<T> decode(ValueNode source, BinarySnapshot bytes, JavaDataCodec<T> codec) {
        T decoded = Objects.requireNonNull(codec.javaType().cast(codec.decodeJava(bytes.copy())));
        if (codec instanceof JavaDataCodec.Snapshotting<T> copying) {
            T stored = Objects.requireNonNull(copying.copy(decoded));
            return new JavaValue<>(source, source.type(), copying.copy(stored), stored);
        }
        return new JavaValue<>(source, source.type(), decoded, null);
    }

    /** 缓存只保存数据。每次交付都使用调用方本次提供的转换器。 */
    @SuppressWarnings("unchecked")
    public <J> J read(JavaDataCodec<?> codec, BinarySnapshot bytes, Class<J> expectedType) {
        var typed = (JavaDataCodec<T>) codec;
        T copy = typed instanceof JavaDataCodec.Snapshotting<T> copying
                ? copying.copy(snapshot) : typed.decodeJava(bytes.copy());
        copy = Objects.requireNonNull(typed.javaType().cast(copy));
        J result = expectedType.cast(copy);
        reference = copy;
        return result;
    }

    @Override @SuppressWarnings("unchecked")
    public T value() {
        T value = reference;
        return type() != null && value instanceof byte[] bytes ? (T) bytes.clone() : value;
    }

    @Override protected Object original() { return reference; }
}

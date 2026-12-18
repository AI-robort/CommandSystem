package org.blackhuhu.commandsystem.util.data_object;

import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.Value;
import org.blackhuhu.commandsystem.util.data_object.snapshot.BinarySnapshot;
import org.blackhuhu.commandsystem.util.data_object.value.ByteValue;
import org.blackhuhu.commandsystem.util.data_object.value.JavaValue;
import org.blackhuhu.commandsystem.util.data_object.snapshot.LuaSnapshot;
import org.blackhuhu.commandsystem.util.data_object.value.LuaValue;

import java.util.Objects;

/** 一个字段共享一个原始节点。派生节点不持有键、DataObject 宿主或业务会话。 */
public abstract class ValueNode {
    private final DataType type;
    final ValueContainer owner;
    ValueNode next = this;
    ValueNode previous = this;

    protected ValueNode(ValueNode source, DataType type) {
        this.type = type;
        this.owner = source == null ? ValueContainer.start(this) : source.owner;
    }

    public final DataType type() { return type; }
    public final boolean isNull() { return DataTypes.NULL.equals(type); }

    public final Value forward() { return owner.neighbor(this, true); }

    public final Value backward() { return owner.neighbor(this, false); }

    /** 原始引用、标量快照或已经解析的受管容器。 */
    protected abstract Object original();

    /** 只在重新组合可写容器后更新派生快照，原始子对象与节点身份保持不变。 */
    protected void refreshContainer(ValueNode next) {
        throw new IllegalStateException("Java 容器直接持有子字段");
    }

    public static ValueNode source(Value field) {
        return ValueContainer.of(field).source();
    }

    public final boolean structured() {
        ValueNode root = owner.source();
        return DataTypes.OBJECT.equals(root.type) || DataTypes.LIST.equals(root.type)
                || root.type == null && root.original() instanceof DataObject;
    }

    public final Object structure() {
        if (!structured()) throw new IllegalArgumentException("字段不是容器");
        return owner.source().original();
    }

    /** 仅复制原始表示。可变容器由调用方决定是共享子对象还是传入隔离后的副本。 */
    final Value fresh(Object container) {
        ValueNode source = owner.source();
        if (source.type == null) return new JavaValue<>(source.original());
        if (container != null) return JavaValue.container(null, source.type, container);
        if (source instanceof JavaValue<?>) return JavaValue.typed(source.type, source.original());
        if (source.original() instanceof BinarySnapshot bytes)
            return new ByteValue(null, source.type, bytes, null);
        return new LuaValue(null, source.type, (LuaSnapshot) source.original(), null);
    }

    @Override public final boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof ValueNode node)) return false;
        ValueNode source = owner.source();
        ValueNode right = node.owner.source();
        if (source == right) return true;
        if (!Objects.equals(source.type, right.type)) return false;
        if (source.type == null) return source.original() == right.original();
        if (!source.structured()) {
            if (source instanceof JavaValue<?> && right instanceof ByteValue bytes)
                return source.owner.matches(bytes.snapshot());
            if (right instanceof JavaValue<?> && source instanceof ByteValue bytes)
                return right.owner.matches(bytes.snapshot());
        }
        return Objects.deepEquals(source.original(), right.original());
    }

    @Override public final int hashCode() {
        ValueNode source = owner.source();
        if (source.type == null) return System.identityHashCode(source.original());
        // 标量两端可能分别只持有 Java 值和字节。计算哈希不能触发编解码或随缓存变化。
        if (!source.structured()) return source.type.hashCode();
        return 31 * source.type.hashCode() + source.original().hashCode();
    }
}

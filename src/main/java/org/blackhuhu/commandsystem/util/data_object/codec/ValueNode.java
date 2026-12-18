package org.blackhuhu.commandsystem.util.data_object.codec;

import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.Value;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;
import org.blackhuhu.commandsystem.util.data_object.binary.BinarySnapshot;
import org.blackhuhu.commandsystem.util.data_object.binary.ByteValue;
import org.blackhuhu.commandsystem.util.data_object.java.JavaValue;
import org.blackhuhu.commandsystem.util.data_object.lua.LuaSnapshot;
import org.blackhuhu.commandsystem.util.data_object.lua.LuaValue;

import java.util.Objects;

/** 一个字段共享一个原始节点。派生节点不持有键、DataObject 宿主或业务会话。 */
public abstract class ValueNode {
    private final DataType type;
    private final ValueNode source;
    private ValueNode next = this;
    private ValueNode previous = this;

    // 环的共享状态只在原始节点上维护。入口随成功读取移动，原始节点用于隔离不同的编解码器。
    private volatile ValueNode entry = this;
    private Object context;
    private BinarySnapshot intermediate;

    protected ValueNode(ValueNode source, DataType type) {
        this.type = type;
        this.source = source == null ? this : source.source;
    }

    public final DataType type() { return type; }
    public final boolean isNull() { return DataTypes.NULL.equals(type); }

    public final Value forward() {
        synchronized (source) { return (Value) next; }
    }

    public final Value backward() {
        synchronized (source) { return (Value) previous; }
    }

    /** 原始引用、标量快照或已经解析的受管容器。 */
    protected abstract Object original();

    /** 只在重新组合可写容器后更新派生快照，原始子对象与节点身份保持不变。 */
    protected void refreshContainer(ValueNode next) {
        throw new IllegalStateException("Java 容器直接持有子字段");
    }

    public static ValueNode source(Value field) {
        if (field instanceof ValueNode node) return node.source;
        throw new IllegalArgumentException("需要受管的字段");
    }

    public final Object structure() {
        if (!DataTypes.OBJECT.equals(type) && !DataTypes.LIST.equals(type))
            throw new IllegalArgumentException("字段不是容器");
        return source.original();
    }

    public static Value current(Value field) {
        if (!(field instanceof ValueNode node)) return field;
        return (Value) node.source.entry;
    }

    /** 仅复制原始表示。可变容器由调用方决定是共享子对象还是传入隔离后的副本。 */
    public final Value fresh(Object container) {
        if (source.type == null) return new JavaValue<>(source.original());
        if (container != null) return JavaValue.container(null, source.type, container);
        if (source.original() instanceof BinarySnapshot bytes)
            return new ByteValue(null, source.type, bytes, null);
        return new LuaValue(null, source.type, (LuaSnapshot) source.original(), null);
    }

    public static Value forWrite(Value input, Value previous) {
        ValueNode root = source(input);
        synchronized (root) {
            if (root.next == root && input == root && (previous == null || source(previous) != root)) return input;
        }
        return root.fresh(DataTypes.OBJECT.equals(root.type) || DataTypes.LIST.equals(root.type)
                ? root.structure() : null);
    }

    /** 优先检查入口，未命中再沿后继查找。节点按身份比较，不能用业务 equals 判断是否回到起点。 */
    final <T extends ValueNode> T find(Object context, Class<T> kind) {
        synchronized (source) {
            if (source.context != context) return kind.isInstance(source) ? kind.cast(source) : null;
            ValueNode start = source.entry;
            ValueNode cursor = start;
            do {
                if (kind.isInstance(cursor)) return kind.cast(cursor);
                cursor = cursor.next;
            } while (cursor != start);
            return null;
        }
    }

    final BinarySnapshot intermediate(Object context) {
        synchronized (source) {
            return source.context == context ? source.intermediate : null;
        }
    }

    /** 只在切换独立编解码器时丢弃派生表示。外部持有的旧节点各自恢复为单节点环。 */
    private void reset(Object context) {
        ValueNode cursor = next;
        while (cursor != this) {
            ValueNode following = cursor.next;
            cursor.next = cursor.previous = cursor;
            cursor = following;
        }
        next = previous = entry = this;
        intermediate = null;
        this.context = context;
    }

    /** 转换在锁外进行，成功后再次检查并发调用是否已经插入了同类节点。 */
    final void publish(Object context, ValueNode target, BinarySnapshot intermediate) {
        synchronized (source) {
            if (source.context != context) source.reset(context);
            ValueNode current = source.entry;
            if (current == target) return;
            if (target.next != target) {
                // 命中的已有节点仍在本环内，直接移动入口，不重复遍历。
                source.entry = target;
                return;
            }
            ValueNode found = source.find(context, target.getClass());
            if (found == null) {
                target.previous = current;
                target.next = current.next;
                current.next.previous = target;
                current.next = target;
                found = target;
            } else if (found != target && !(found instanceof JavaValue<?>)
                    && (DataTypes.OBJECT.equals(type) || DataTypes.LIST.equals(type))) {
                found.refreshContainer(target);
            }
            if (found instanceof ByteValue) source.intermediate = null;
            else if (intermediate != null && source.find(context, ByteValue.class) == null)
                source.intermediate = intermediate;
            source.entry = found;
        }
    }

    @Override public final boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof ValueNode node)) return false;
        if (source == node.source) return true;
        if (!Objects.equals(source.type, node.source.type)) return false;
        return source.type == null ? source.original() == node.source.original()
                : source.original().equals(node.source.original());
    }

    @Override public final int hashCode() {
        if (source.type == null) return System.identityHashCode(source.original());
        return 31 * source.type.hashCode() + source.original().hashCode();
    }
}

package org.blackhuhu.commandsystem.util.data_object;

import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.Value;
import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.api.data.codec.JavaDataCodec;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs;
import org.blackhuhu.commandsystem.util.data_object.snapshot.BinarySnapshot;
import org.blackhuhu.commandsystem.util.data_object.value.ByteValue;
import org.blackhuhu.commandsystem.util.data_object.value.JavaValue;
import org.blackhuhu.commandsystem.util.data_object.snapshot.LuaSnapshot;
import org.blackhuhu.commandsystem.util.data_object.value.LuaValue;
import org.squiddev.cobalt.Constants;

import java.util.Objects;

/** 同一个字段始终使用同一个环。节点、容器都不保存编解码器或捕获编解码器的回调。 */
public final class ValueContainer implements org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer {
    private static final class Ring {
        final ValueNode source;
        volatile ValueNode entry;
        Object context;
        BinarySnapshot intermediate;

        Ring(ValueNode source) {
            this.source = source;
            entry = source;
        }
    }

    private final Ring ring;

    public ValueContainer(Value initial) {
        this(of(initial).ring);
    }

    private ValueContainer(Ring ring) { this.ring = ring; }

    static ValueContainer start(ValueNode source) {
        return new ValueContainer(new Ring(source));
    }

    /** 直接按节点转换和按键读取共享同一容器。 */
    public static ValueContainer of(Value field) {
        if (field instanceof ValueNode node) return node.owner;
        throw new IllegalArgumentException("需要受管的字段");
    }

    static ValueContainer input(Object value) {
        if (value instanceof Value || value instanceof org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer)
            return field(value);
        return of(new JavaValue<>(value));
    }

    static ValueContainer field(Object field) {
        if (field instanceof ValueContainer container) return container;
        if (field instanceof org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer container)
            return of(container.current());
        if (field instanceof Value value) return of(value);
        throw new IllegalArgumentException("字段表只接受 Value 或 ValueContainer");
    }

    ValueNode source() { return ring.source; }

    Value neighbor(ValueNode node, boolean forward) {
        synchronized (ring) {
            return (Value) (forward ? node.next : node.previous);
        }
    }

    @Override public Value current() { return (Value) ring.entry; }

    ValueContainer forWrite(ValueContainer previous) {
        ValueNode root = ring.source;
        synchronized (ring) {
            if (root.next == root && (previous == null || previous.ring != ring)) return this;
        }
        return of(root.fresh(structured() ? root.structure() : null));
    }

    private boolean structured() {
        return ring.source.structured();
    }

    /** 目标可能就是入口。判断是否绕回起点必须使用节点身份。 */
    private <T extends ValueNode> T find(Object context, Class<T> kind) {
        synchronized (ring) {
            if (ring.context != context) return kind.isInstance(ring.source) ? kind.cast(ring.source) : null;
            ValueNode start = ring.entry;
            ValueNode cursor = start;
            do {
                if (kind.isInstance(cursor)) return kind.cast(cursor);
                cursor = cursor.next;
            } while (cursor != start);
            return null;
        }
    }

    private void reset(Object context) {
        ValueNode root = ring.source;
        ValueNode cursor = root.next;
        while (cursor != root) {
            ValueNode following = cursor.next;
            cursor.next = cursor.previous = cursor;
            cursor = following;
        }
        root.next = root.previous = ring.entry = root;
        ring.intermediate = null;
        ring.context = context;
    }

    /** 在锁外完成业务转换，再复核同类型节点，避免并发读取重复挂接。 */
    private void publish(Object context, ValueNode target, BinarySnapshot intermediate) {
        synchronized (ring) {
            if (ring.context != context) reset(context);
            ValueNode current = ring.entry;
            if (target == current) return;
            if (target.next != target) {
                ring.entry = target;
                return;
            }
            ValueNode found = find(context, target.getClass());
            if (found == null) {
                target.previous = current;
                target.next = current.next;
                current.next.previous = target;
                current.next = target;
                found = target;
            } else if (found != target && !(found instanceof JavaValue<?>) && structured()) {
                found.refreshContainer(target);
            }
            if (found instanceof ByteValue) ring.intermediate = null;
            else if (intermediate != null && find(context, ByteValue.class) == null)
                ring.intermediate = intermediate;
            ring.entry = found;
        }
    }

    // 直接交付原始数据时只移动入口，不查询注册表。
    private void selectSource() {
        synchronized (ring) { ring.entry = ring.source; }
    }

    private static <T> T checkedJava(JavaValue<?> java, Class<T> expectedType) {
        Object reference = java.value();
        if (!expectedType.isInstance(reference)) throw new IllegalArgumentException("Java 类型不匹配 " + expectedType);
        return expectedType.cast(reference);
    }

    @Override public <T> T toJava(Class<T> expectedType) {
        Objects.requireNonNull(expectedType);
        if (ring.source instanceof JavaValue<?> java) {
            T value = checkedJava(java, expectedType);
            selectSource();
            return value;
        }
        return readJava(DataObjectTypeRegister.shared(), expectedType);
    }

    @Override public org.squiddev.cobalt.LuaValue toLua() {
        if (!structured() && ring.source instanceof LuaValue lua) {
            var value = lua.value();
            selectSource();
            return value;
        }
        return readLua(DataObjectTypeRegister.shared(), null);
    }

    @Override public byte[] toBytes() {
        if (!structured() && ring.source instanceof ByteValue bytes) {
            var value = bytes.value();
            selectSource();
            return value;
        }
        var fields = DataObjectTypeRegister.shared();
        return encodingType(fields) == null ? null : encode(fields);
    }

    /** 缓存以当前调用环境的独立标识区分，不通过标识反向持有注册表。 */
    private static Object context(DataCodecRegistry fields) {
        Objects.requireNonNull(fields);
        return fields instanceof org.blackhuhu.commandsystem.util.data_object.codec.DataCodecRegistry local
                ? local.context() : new Object();
    }

    /** 协议依据原始节点确定，切换环入口不会改变原始引用的传输资格。 */
    public static DataType protocol(DataCodecRegistry fields, ValueNode source) {
        return source.type() != null ? source.type() : fields.automaticType(source.original());
    }

    /** 跨表示转换需要先取得字节。已有字节和协议空值不需要源编码器。 */
    private DataType encodingType(DataCodecRegistry fields) {
        var source = ring.source;
        DataType type = protocol(fields, source);
        if (type == null || source instanceof ByteValue || source.isNull()) return type;
        boolean supported = source instanceof LuaValue ? fields.hasLua(type) : fields.hasJava(type);
        return supported ? type : null;
    }

    private DataType protocol(DataCodecRegistry fields) {
        DataType type = protocol(fields, ring.source);
        if (type == null) throw new IllegalArgumentException("未登记的原始 Java 引用不能转换");
        return type;
    }

    private static <T> byte[] encodeJava(JavaDataCodec<T> codec, Object value) {
        return codec.encodeJava(codec.javaType().cast(value));
    }

    /** 只有标量才能直接复用中转字节。容器必须反映子字段的当前内容。 */
    private BinarySnapshot binary(DataCodecRegistry fields, Object context, ByteValue cached) {
        int limit = fields.limits().valueBytes();
        if (structured()) {
            Object content = ring.source.structure();
            if (content instanceof DataObject object)
                return new BinarySnapshot(fields.objectCodec().encode(object, fields), limit);
            @SuppressWarnings("unchecked")
            var list = (java.util.List<org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer>) content;
            return new BinarySnapshot(fields.listCodec().encode(list, fields), limit);
        }
        if (cached != null) {
            if (cached.snapshot().size() > limit) throw new IllegalArgumentException("字段字节超限");
            return cached.snapshot();
        }
        synchronized (ring) {
            if (ring.context == context && ring.intermediate != null) return ring.intermediate;
        }
        DataType type = protocol(fields);
        try {
            byte[] bytes;
            if (ring.source.isNull()) bytes = new byte[0];
            else if (ring.source instanceof LuaValue lua)
                bytes = fields.luaCodec(type).encodeLua(lua.value());
            else bytes = encodeJava(fields.javaCodec(type), ring.source.original());
            return new BinarySnapshot(bytes, limit);
        } catch (RuntimeException error) {
            throw conversion(type, "二进制", error);
        }
    }

    public <T> T readJava(DataCodecRegistry fields, Class<T> expectedType) {
        Objects.requireNonNull(expectedType);
        Object context = context(fields);
        var source = ring.source;
        if (source.isNull()) throw new IllegalArgumentException("显式空值不能转换为 Java 数据");
        JavaValue<?> java = find(context, JavaValue.class);
        BinarySnapshot bytes = null;
        try {
            T result;
            if (source instanceof JavaValue<?> || structured()) {
                if (java == null) java = JavaValue.container(source, source.type(), source.structure());
                result = checkedJava(java, expectedType);
            } else {
                if (encodingType(fields) == null || !fields.hasJava(source.type())) return null;
                var decoder = fields.javaCodec(source.type());
                if (java == null || !(decoder instanceof JavaDataCodec.Snapshotting<?>))
                    bytes = binary(fields, context, find(context, ByteValue.class));
                if (java == null) {
                    java = JavaValue.decode(source, bytes, decoder);
                    result = checkedJava(java, expectedType);
                } else {
                    result = java.read(decoder, bytes, expectedType);
                }
            }
            publish(context, java, bytes);
            return result;
        } catch (RuntimeException error) {
            throw conversion(source.type(), "Java", error);
        }
    }

    /** 组装 Lua 表时用 nil 省略不支持的字段，避免向 Cobalt 写入 Java null。 */
    public org.squiddev.cobalt.LuaValue readLua(DataCodecRegistry fields) {
        return readLua(fields, Constants.NIL);
    }

    private org.squiddev.cobalt.LuaValue readLua(DataCodecRegistry fields, org.squiddev.cobalt.LuaValue missing) {
        Object context = context(fields);
        var source = ring.source;
        LuaValue lua = find(context, LuaValue.class);
        BinarySnapshot bytes = null;
        try {
            if (structured()) {
                lua = new LuaValue(source, protocol(fields), BuiltinCodecs.luaStructure(fields, source.structure()), null);
            } else if (lua == null) {
                DataType type = encodingType(fields);
                if (type == null || !fields.hasLua(type)) return missing;
                org.squiddev.cobalt.LuaValue result = Constants.NIL;
                if (!source.isNull()) {
                    var decoder = fields.luaCodec(type);
                    bytes = binary(fields, context, find(context, ByteValue.class));
                    result = decoder.decodeLua(bytes.copy());
                    if (result == null || result.isNil()) throw new IllegalArgumentException("缺少 Lua 数据");
                }
                lua = new LuaValue(source, type, new LuaSnapshot(result, fields.limits()), null);
            }
            var copy = lua.value();
            publish(context, lua, bytes);
            return copy;
        } catch (RuntimeException error) {
            throw conversion(source.type(), "Lua", error);
        }
    }

    public byte[] encode(DataCodecRegistry fields) {
        Object context = context(fields);
        ByteValue bytes = find(context, ByteValue.class);
        BinarySnapshot snapshot = binary(fields, context, bytes);
        if (bytes == null || !bytes.snapshot().equals(snapshot))
            bytes = new ByteValue(ring.source, protocol(fields), snapshot, null);
        byte[] result = snapshot.copy();
        publish(context, bytes, null);
        return result;
    }

    private static IllegalArgumentException conversion(DataType type, String target, RuntimeException error) {
        return new IllegalArgumentException(type + " 转为 " + target + " 失败，" + error.getMessage(), error);
    }

    /** 只在 Java 与协议字节跨表示比较时使用。比较不发布新节点，不转动入口。 */
    boolean matches(BinarySnapshot expected) {
        synchronized (ring) {
            if (ring.intermediate != null) return expected.equals(ring.intermediate);
            ByteValue encoded = find(ring.context, ByteValue.class);
            if (encoded != null) return expected.equals(encoded.snapshot());
        }
        var fields = DataObjectTypeRegister.shared();
        if (!fields.hasJava(ring.source.type())) return false;
        try {
            return expected.equals(binary(fields, fields.context(), null));
        } catch (IllegalArgumentException incompatible) {
            return false;
        }
    }

    @Override public boolean equals(Object other) {
        return this == other || other instanceof ValueContainer field && ring.source.equals(field.ring.source);
    }

    @Override public int hashCode() { return ring.source.hashCode(); }
}

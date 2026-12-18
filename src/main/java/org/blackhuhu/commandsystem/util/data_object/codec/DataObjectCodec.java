package org.blackhuhu.commandsystem.util.data_object.codec;

import com.google.common.base.Utf8;
import com.mojang.serialization.Codec;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.Value;
import org.blackhuhu.commandsystem.api.data.codec.JavaDataCodec;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;
import org.blackhuhu.commandsystem.util.data_object.binary.BinarySnapshot;
import org.blackhuhu.commandsystem.util.data_object.binary.ByteValue;
import org.blackhuhu.commandsystem.util.data_object.java.JavaContainers;
import org.blackhuhu.commandsystem.util.data_object.java.JavaValue;
import org.blackhuhu.commandsystem.util.data_object.lua.LuaContainers;
import org.blackhuhu.commandsystem.util.data_object.lua.LuaSnapshot;
import org.blackhuhu.commandsystem.util.data_object.lua.LuaValue;
import org.squiddev.cobalt.Constants;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * 格式 1 使用大端序。对象头为 int 版本、旧修订号占用的 16 字节保留区和 int 字段数。
 * 字段依次为 UTF-8 键、类型标识、int 类型版本和内容。字符串及内容均以 int 字节数开头。
 * 列表以 int 元素数开头，元素沿用字段格式，省略键。每次读写独享一份整树额度。
 */
public final class DataObjectCodec implements org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec {
    public static final Limits DEFAULT_LIMITS = new Limits(16 << 20, 16_384, 1024, 8 << 20, 64, 100_000);

    private final Object context = new Object();
    private final DataCodecRegistry registry;
    private final Limits limits;
    private final Codec<DataObject> structured;

    public DataObjectCodec(DataCodecRegistry registry, Limits limits) {
        if (limits == null || limits.objectBytes() <= 0 || limits.fields() <= 0 || limits.keyBytes() <= 0
                || limits.valueBytes() <= 0 || limits.depth() <= 0 || limits.elements() <= 0) {
            throw new IllegalArgumentException("所有数据限额必须为正数");
        }
        this.registry = Objects.requireNonNull(registry);
        registry.requireFrozen();
        this.limits = limits;
        this.structured = StructuredDataCodec.create(this);
    }

    @Override public Limits limits() { return limits; }
    @Override public int formatVersion() { return 1; }
    @Override public Codec<DataObject> structured() { return structured; }

    @Override public DataObject fromMap(Map<String, ?> fields) {
        return new JavaContainers(this, registry).fromMap(fields);
    }

    @Override public Value fromJava(Object value) {
        if (value == null) return fromBytes(DataTypes.NULL, new byte[0]);
        if (value instanceof Value field) {
            if (ValueNode.source(field).type() == null) throw new IllegalArgumentException("原始引用需要显式转换");
            return field;
        }
        var type = registry.inferJavaType(value).orElseThrow(() ->
                new IllegalArgumentException("无法推断唯一的数据类型 " + value.getClass().getName()));
        return fromJava(type, value);
    }

    @Override public Value fromJava(DataType type, Object value) {
        DataCodecRegistry.checkType(type);
        if (value == null || value instanceof Value || DataTypes.NULL.equals(type))
            throw new IllegalArgumentException("非法 Java 数据");
        if (DataTypes.structural(type)) return new JavaContainers(this, registry).convert(type, value);
        try {
            return fromBytes(type, encodeJava(registry.javaCodec(type), value));
        } catch (RuntimeException error) {
            throw conversion(type, "Java → 二进制", error);
        }
    }

    @Override public ByteValue fromBytes(DataType type, byte[] bytes) {
        DataCodecRegistry.checkType(type);
        var snapshot = new BinarySnapshot(bytes, limits.valueBytes());
        if (DataTypes.NULL.equals(type) && snapshot.size() != 0) throw new IllegalArgumentException("显式空值不能携带内容");
        Object parsed = null;
        if (DataTypes.OBJECT.equals(type)) parsed = decode(snapshot.copy());
        if (DataTypes.LIST.equals(type)) parsed = decodeList(snapshot.copy());
        return new ByteValue(null, type, snapshot, parsed);
    }

    @Override public LuaValue fromLua(DataType type, org.squiddev.cobalt.LuaValue value) {
        DataCodecRegistry.checkType(type);
        if (value == null || value.isNil() != DataTypes.NULL.equals(type))
            throw new IllegalArgumentException("Lua 类型冲突 " + type);
        var snapshot = new LuaSnapshot(value, limits);
        Object parsed = container(type) ? new LuaContainers(this).read(type, snapshot.copy()) : null;
        return new LuaValue(null, type, snapshot, parsed);
    }

    private static boolean container(DataType type) {
        return DataTypes.OBJECT.equals(type) || DataTypes.LIST.equals(type);
    }

    /** 原始引用始终按本次注册表判断。以前的转换不能赋予另一个注册表传输该引用的能力。 */
    private DataType protocol(ValueNode source) {
        if (source.type() != null) return source.type();
        return registry.automaticType(source.original());
    }

    public boolean canEncode(Value field) {
        return protocol(ValueNode.source(field)) != null;
    }

    @Override public <J> J toJava(Value field, Class<J> expectedType) {
        ValueNode source = ValueNode.source(field);
        if (source.isNull()) throw new IllegalArgumentException("显式空值不能转换为 Java 数据");
        JavaValue<?> java = source.find(context, JavaValue.class);
        BinarySnapshot bytes = null;
        try {
            if (java == null) {
                if (container(source.type())) {
                    java = JavaValue.container(source, source.type(), source.structure());
                } else {
                    var decoder = registry.javaCodec(source.type());
                    bytes = binary(source, source.find(context, ByteValue.class));
                    java = JavaValue.decode(source, bytes, decoder);
                }
            }
            J result = expectedType.cast(java.value());
            if (result == null) throw new IllegalArgumentException("Java 转换器返回空值");
            source.publish(context, java, bytes);
            return result;
        } catch (RuntimeException error) {
            throw conversion(source.type(), "数据 → Java", error);
        }
    }

    @Override public org.squiddev.cobalt.LuaValue toLua(Value field) {
        ValueNode source = ValueNode.source(field);
        DataType type = protocol(source);
        if (type == null) throw new IllegalArgumentException("未登记的原始 Java 引用不能转为 Lua");
        LuaValue lua = source.find(context, LuaValue.class);
        BinarySnapshot bytes = null;
        try {
            if (lua == null || container(type)) {
                org.squiddev.cobalt.LuaValue result;
                if (source.isNull()) result = Constants.NIL;
                else if (container(type)) {
                    result = new LuaContainers(this).write(source.structure(), (child, table) ->
                            child.publish(context, new LuaValue(child, child.type(), table, null), null));
                }
                else {
                    var decoder = registry.luaCodec(type);
                    bytes = binary(source, source.find(context, ByteValue.class));
                    result = decoder.decodeLua(bytes.copy());
                    if (result == null || result.isNil()) throw new IllegalArgumentException("缺少 Lua 数据");
                }
                lua = new LuaValue(source, type, new LuaSnapshot(result, limits), null);
            }
            var copy = lua.value();
            source.publish(context, lua, bytes);
            return copy;
        } catch (RuntimeException error) {
            throw conversion(type, "数据 → Lua", error);
        }
    }

    @Override public byte[] toBytes(Value field) {
        ValueNode source = ValueNode.source(field);
        ByteValue bytes = source.find(context, ByteValue.class);
        BinarySnapshot snapshot = binary(source, bytes);
        if (bytes == null || !bytes.snapshot().equals(snapshot))
            bytes = new ByteValue(source, protocol(source), snapshot, null);
        byte[] result = snapshot.copy();
        source.publish(context, bytes, null);
        return result;
    }

    /** 中转结果先留在本次调用中。最终目标转换失败时不切换字段的当前表示。 */
    private BinarySnapshot binary(ValueNode source, ByteValue cached) {
        var type = protocol(source);
        if (type == null) throw new IllegalArgumentException("未登记的原始 Java 引用不能写出");
        if (container(type)) {
            return new Traversal().serialize(source.structure(), limits.valueBytes());
        }
        if (cached != null) {
            var bytes = cached.snapshot();
            if (bytes.size() > limits.valueBytes()) throw new IllegalArgumentException("字段字节超限");
            return bytes;
        }
        BinarySnapshot intermediate = source.intermediate(context);
        if (intermediate != null) return intermediate;
        try {
            byte[] result;
            if (source.isNull()) result = new byte[0];
            else if (source instanceof LuaValue lua) result = registry.luaCodec(type).encodeLua(lua.value());
            else result = encodeJava(registry.javaCodec(type), source.original());
            return new BinarySnapshot(result, limits.valueBytes());
        } catch (RuntimeException error) {
            throw conversion(type, "数据 → 二进制", error);
        }
    }

    private static IllegalArgumentException conversion(DataType type, String target, RuntimeException error) {
        return new IllegalArgumentException(type + " " + target + " 转换失败，" + error.getMessage(), error);
    }

    private static <T> byte[] encodeJava(JavaDataCodec<T> codec, Object value) {
        return codec.encodeJava(coerce(codec.javaType(), value));
    }

    private static <T> T coerce(Class<T> type, Object value) {
        if (type == Long.class && (value instanceof Byte || value instanceof Short || value instanceof Integer))
            value = ((Number) value).longValue();
        else if (type == Double.class && value instanceof Float f) value = f.doubleValue();
        if (!type.isInstance(value)) throw new IllegalArgumentException("Java 类型不匹配 " + type);
        return type.cast(value);
    }

    public void key(String name) {
        if (name == null || name.isEmpty() || name.length() > limits.keyBytes()
                || Utf8.encodedLength(name) > limits.keyBytes()) {
            throw new IllegalArgumentException("字段名为空或超出 UTF-8 字节限额");
        }
    }

    @Override
    public byte[] encode(DataObject object) {
        if (object == null) {
            throw new IllegalArgumentException("对象不能为空");
        }
        return new Traversal().serialize(object, limits.objectBytes()).copy();
    }

    @Override
    public DataObject decode(byte[] bytes) {
        return read(bytes, limits.objectBytes(), in -> new Traversal().readObject(in, 1));
    }

    private List<Value> decodeList(byte[] bytes) {
        return read(bytes, limits.valueBytes(), in -> new Traversal().readList(in, 1));
    }

    private static <T> T read(byte[] bytes, int limit, Function<ByteBuf, T> reader) {
        if (bytes == null || bytes.length > limit) {
            throw new IllegalArgumentException("输入为空或超出字节限额");
        }
        ByteBuf in = Unpooled.wrappedBuffer(bytes);
        try {
            T value = reader.apply(in);
            requireEnd(in);
            return value;
        } catch (IndexOutOfBoundsException ex) {
            throw new IllegalArgumentException("数据被截断", ex);
        } finally {
            in.release();
        }
    }

    private static void requireEnd(ByteBuf in) {
        if (in.isReadable()) {
            throw new IllegalArgumentException("容器有多余字节");
        }
    }

    private static ByteBuf readSlice(ByteBuf in, int limit) {
        int size = in.readInt();
        if (size < 0 || size > limit || size > in.readableBytes()) {
            throw new IllegalArgumentException("长度非法、数据被截断或超过字节限额");
        }
        return in.readSlice(size);
    }

    private static String readText(ByteBuf in, int limit) {
        ByteBuf text = readSlice(in, limit);
        if (!text.isReadable() || !ByteBufUtil.isText(text, StandardCharsets.UTF_8)) {
            throw new IllegalArgumentException("空名称或非法 UTF-8");
        }
        return text.toString(StandardCharsets.UTF_8);
    }

    private static void writeText(ByteBuf out, String text) {
        int bytes = Utf8.encodedLength(text);
        out.writeInt(bytes);
        ByteBufUtil.reserveAndWriteUtf8(out, text, bytes);
    }

    /** 同一棵树的读写和 Java 导入使用相同的深度定义及元素计数规则。 */
    public final class Traversal {
        private int remaining = limits.elements();
        private record Container(ValueNode source, int offset, int length) {}
        private final List<Container> containers = new ArrayList<>();

        private BinarySnapshot serialize(Object root, int limit) {
            ByteBuf out = Unpooled.buffer(Math.min(256, limit), limit);
            try {
                writeContainer(out, root, 1);
                var snapshot = new BinarySnapshot(ByteBufUtil.getBytes(out, 0, out.writerIndex(), false), limit);
                for (var part : containers) {
                    var source = part.source();
                    var slice = snapshot.slice(part.offset(), part.length());
                    source.publish(context, new ByteValue(source, source.type(), slice, null), null);
                }
                return snapshot;
            } catch (IndexOutOfBoundsException ex) {
                throw new IllegalArgumentException("编码结果超出字节限额", ex);
            } finally {
                out.release();
            }
        }

        public void consume(int count, int depth, boolean object) {
            if (depth > limits.depth() || count < 0 || count > remaining || object && count > limits.fields()) {
                throw new IllegalArgumentException("嵌套过深或字段、元素数量非法");
            }
            remaining -= count;
        }

        /** 父容器已计算字段或列表项本身。复用整棵子树时还需扣除内部的字段和列表项。 */
        public void embedded(Value value, int depth) {
            if (DataTypes.OBJECT.equals(value.type()) || DataTypes.LIST.equals(value.type()))
                writeContainer(null, ValueNode.source(value).structure(), depth);
        }

        @SuppressWarnings("unchecked")
        private void writeContainer(ByteBuf out, Object content, int depth) {
            int start = out == null ? 0 : out.writerIndex();
            if (content instanceof DataObject object) {
                writeObject(out, object, depth);
                if (out != null && out.writerIndex() - start > limits.objectBytes())
                    throw new IllegalArgumentException("对象长度超限");
            } else {
                writeList(out, (List<Value>) content, depth);
            }
        }

        private void writeObject(ByteBuf out, DataObject object, int depth) {
            Map<String, Value> fields = object.values();
            // 外部实现可能使用按引用比较键的 Map，写入前按字段名内容检查唯一性。
            if (!(object instanceof org.blackhuhu.commandsystem.util.data_object.DataObject)) {
                if (fields.size() > limits.fields() || fields.size() > remaining) {
                    throw new IllegalArgumentException("对象字段数超限");
                }
                Map<String, Value> canonical = new LinkedHashMap<>(fields);
                if (canonical.size() != fields.size()) {
                    throw new IllegalArgumentException("重复字段名");
                }
                fields = canonical;
            }
            // 保留格式 1 的对象头布局。旧修订号不再参与数据读取。
            if (out != null) out.writeInt(formatVersion()).writeZero(16);
            writeFields(out, fields, depth);
        }

        private void writeFields(ByteBuf out, Map<String, Value> fields, int depth) {
            int count = fields.size();
            for (Value value : fields.values()) if (!canEncode(value)) count--;
            consume(count, depth, true);
            if (out != null) out.writeInt(count);
            for (var field : fields.entrySet()) {
                if (!canEncode(field.getValue())) continue;
                key(field.getKey());
                if (out != null) {
                    writeText(out, field.getKey());
                }
                try {
                    writeValue(out, field.getValue(), depth);
                } catch (IllegalArgumentException failure) {
                    throw new IllegalArgumentException(field.getKey() + " → 二进制 " + failure.getMessage(), failure);
                }
            }
        }

        private void writeList(ByteBuf out, List<Value> list, int depth) {
            consume(list.size(), depth, false);
            if (out != null) {
                out.writeInt(list.size());
            }
            for (int index = 0; index < list.size(); index++) {
                try {
                    writeValue(out, list.get(index), depth);
                } catch (IllegalArgumentException failure) {
                    throw new IllegalArgumentException("[" + index + "] → 二进制 " + failure.getMessage(), failure);
                }
            }
        }

        private void writeValue(ByteBuf out, Value value, int depth) {
            if (value == null) {
                throw new IllegalArgumentException("字段和列表元素必须使用显式空值");
            }
            if (out == null) {
                embedded(value, depth + 1);
                return;
            }
            ValueNode source = ValueNode.source(value);
            DataType type = protocol(source);
            DataCodecRegistry.checkType(type);
            writeText(out, type.id());
            out.writeInt(type.version());
            // 在同一缓冲区内写完整棵树，回填长度，避免为每个子对象单独编码。
            int sizeAt = out.writerIndex();
            out.writeInt(0);
            int start = out.writerIndex();
            if (DataTypes.OBJECT.equals(type) || DataTypes.LIST.equals(type)) {
                writeContainer(out, source.structure(), depth + 1);
            } else {
                byte[] bytes = toBytes(value);
                if (DataTypes.NULL.equals(type) && bytes.length != 0)
                    throw new IllegalArgumentException("显式空值不能携带内容");
                out.writeBytes(bytes);
            }
            int size = out.writerIndex() - start;
            if (size > limits.valueBytes()) throw new IllegalArgumentException("字段长度超限");
            out.setInt(sizeAt, size);
            if (container(type)) containers.add(new Container(source, start, size));
        }

        private DataObject readObject(ByteBuf in, int depth) {
            if (in.readableBytes() > limits.objectBytes() || in.readInt() != formatVersion()) {
                throw new IllegalArgumentException("对象过大或不支持的对象格式版本");
            }
            in.skipBytes(16);
            int count = in.readInt();
            consume(count, depth, true);
            Map<String, Value> fields = new LinkedHashMap<>();
            for (int i = 0; i < count; i++) {
                String key = readText(in, limits.keyBytes());
                if (fields.containsKey(key)) {
                    throw new IllegalArgumentException("重复字段 " + key);
                }
                fields.put(key, readValue(in, depth));
            }
            return new org.blackhuhu.commandsystem.util.data_object.DataObject(fields);
        }

        private List<Value> readList(ByteBuf in, int depth) {
            int count = in.readInt();
            consume(count, depth, false);
            // 未验证实际内容前，不能按报文声明的元素数分配。
            List<Value> list = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                list.add(readValue(in, depth));
            }
            return List.copyOf(list);
        }

        private Value readValue(ByteBuf in, int depth) {
            DataType type = new DataType(readText(in, limits.objectBytes()), in.readInt());
            DataCodecRegistry.checkType(type);
            ByteBuf body = readSlice(in, limits.valueBytes());
            if (DataTypes.OBJECT.equals(type) || DataTypes.LIST.equals(type)) {
                Object parsed = DataTypes.OBJECT.equals(type) ? readObject(body, depth + 1) : readList(body, depth + 1);
                requireEnd(body);
                return JavaValue.container(null, type, parsed);
            }
            if (DataTypes.NULL.equals(type) && body.isReadable()) {
                throw new IllegalArgumentException("显式空值不能携带内容");
            }
            return fromBytes(type, ByteBufUtil.getBytes(body));
        }
    }
}

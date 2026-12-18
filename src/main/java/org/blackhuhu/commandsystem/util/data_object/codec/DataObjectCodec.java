package org.blackhuhu.commandsystem.util.data_object.codec;

import com.google.common.base.Utf8;
import com.mojang.serialization.Codec;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.data.LocalValue;
import org.blackhuhu.commandsystem.api.data.Value;
import org.blackhuhu.commandsystem.api.data.codec.JavaDataCodec;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;
import org.blackhuhu.commandsystem.util.data_object.binary.BinarySnapshot;
import org.blackhuhu.commandsystem.util.data_object.java.JavaContainers;
import org.blackhuhu.commandsystem.util.data_object.lua.LuaContainers;
import org.blackhuhu.commandsystem.util.data_object.lua.LuaSnapshot;
import org.squiddev.cobalt.Constants;
import org.squiddev.cobalt.LuaValue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 格式 1 使用大端序。对象头为 int 版本、旧修订号占用的 16 字节保留区和 int 字段数。
 * 字段依次为 UTF-8 键、类型标识、int 类型版本和内容。字符串及内容均以 int 字节数开头。
 * 列表以 int 元素数开头，元素沿用字段格式，省略键。每次读写独享一份整树额度。
 */
public final class DataObjectCodec implements org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec {
    public static final Limits DEFAULT_LIMITS = new Limits(16 << 20, 16_384, 1024, 8 << 20, 64, 100_000);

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

    @Override public DataValue fromJava(Object value) {
        if (value == null) return fromBytes(DataTypes.NULL, new byte[0]);
        if (value instanceof DataValue field) return requireData(field);
        var type = registry.inferJavaType(value).orElseThrow(() ->
                new IllegalArgumentException("无法推断唯一的数据类型 " + value.getClass().getName()));
        return fromJava(type, value);
    }

    @Override public DataValue fromJava(DataType type, Object value) {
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

    @Override public DataValue fromBytes(DataType type, byte[] bytes) {
        DataCodecRegistry.checkType(type);
        if (bytes == null || bytes.length > limits.valueBytes() || DataTypes.NULL.equals(type) && bytes.length != 0)
            throw new IllegalArgumentException("字段长度非法 " + type);
        Object source;
        if (DataTypes.OBJECT.equals(type)) source = decode(bytes);
        else if (DataTypes.LIST.equals(type)) source = decodeList(bytes);
        else source = new BinarySnapshot(bytes, limits.valueBytes());
        return new org.blackhuhu.commandsystem.util.data_object.DataValue(type, source);
    }

    @Override public DataValue fromLua(DataType type, LuaValue value) {
        DataCodecRegistry.checkType(type);
        if (value == null || value.isNil() != DataTypes.NULL.equals(type))
            throw new IllegalArgumentException("Lua 类型冲突 " + type);
        var snapshot = new LuaSnapshot(value, limits);
        if (value.isNil()) return fromJava(null);
        Object source = DataTypes.structural(type) ? new LuaContainers(this).read(type, snapshot.copy()) : snapshot;
        return new org.blackhuhu.commandsystem.util.data_object.DataValue(type, source);
    }

    private static org.blackhuhu.commandsystem.util.data_object.DataValue requireData(Value field) {
        if (field instanceof org.blackhuhu.commandsystem.util.data_object.DataValue data) return data;
        throw new IllegalArgumentException("需要可传输的数据字段");
    }

    @Override public <J> J toJava(Value field, Class<J> expectedType) {
        if (field instanceof LocalValue<?> local) {
            Object reference = local.value();
            if (!expectedType.isInstance(reference)) throw new IllegalArgumentException("本地引用类型不符");
            return expectedType.cast(reference);
        }
        var data = requireData(field);
        if (data.isNull()) throw new IllegalArgumentException("显式空值不能转换为 Java 数据");
        var type = data.type();
        if (DataTypes.structural(type)) return coerce(expectedType, data.content());
        try {
            var decoder = registry.javaCodec(type);
            return coerce(expectedType, decoder.javaType().cast(decoder.decodeJava(toBytes(data))));
        } catch (RuntimeException error) {
            throw conversion(type, "二进制 → Java", error);
        }
    }

    @Override public LuaValue toLua(Value field) {
        var data = requireData(field);
        if (data.isNull()) return Constants.NIL;
        Object content = data.content();
        if (content instanceof LuaSnapshot lua) return lua.copy();
        var type = data.type();
        try {
            LuaValue result = DataTypes.structural(type) ? new LuaContainers(this).write(content)
                    : registry.luaCodec(type).decodeLua(binaryCopy((BinarySnapshot) content));
            if (result == null || result.isNil()) throw new IllegalArgumentException("缺少 Lua 数据");
            return new LuaSnapshot(result, limits).copy();
        } catch (RuntimeException error) {
            throw conversion(type, "数据 → Lua", error);
        }
    }

    @Override public byte[] toBytes(Value field) {
        var data = requireData(field);
        var type = data.type();
        // 同一字段可从二进制切换到 Lua 表示，本次转换只读取一次内容。
        Object content = data.content();
        if (content instanceof BinarySnapshot bytes) return binaryCopy(bytes);
        if (content instanceof LuaSnapshot lua) {
            try {
                byte[] encoded = registry.luaCodec(type).encodeLua(lua.copy());
                if (encoded == null || encoded.length > limits.valueBytes())
                    throw new IllegalArgumentException("字段字节超限或为空");
                return encoded.clone();
            } catch (RuntimeException error) {
                throw conversion(type, "Lua → 二进制", error);
            }
        }
        return write(limits.valueBytes(), out -> new Traversal().writeContainer(out, content, 1));
    }

    private byte[] binaryCopy(BinarySnapshot bytes) {
        if (bytes.size() > limits.valueBytes()) throw new IllegalArgumentException("字段字节超限");
        return bytes.copy();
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
        return write(limits.objectBytes(), out -> new Traversal().writeObject(out, object, 1));
    }

    private static byte[] write(int limit, Consumer<ByteBuf> writer) {
        ByteBuf out = Unpooled.buffer(Math.min(256, limit), limit);
        try {
            writer.accept(out);
            return ByteBufUtil.getBytes(out);
        } catch (IndexOutOfBoundsException ex) {
            throw new IllegalArgumentException("编码结果超出字节限额", ex);
        } finally {
            out.release();
        }
    }

    @Override
    public DataObject decode(byte[] bytes) {
        return read(bytes, limits.objectBytes(), in -> new Traversal().readObject(in, 1));
    }

    private List<DataValue> decodeList(byte[] bytes) {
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

        public void consume(int count, int depth, boolean object) {
            if (depth > limits.depth() || count < 0 || count > remaining || object && count > limits.fields()) {
                throw new IllegalArgumentException("嵌套过深或字段、元素数量非法");
            }
            remaining -= count;
        }

        /** 父容器已计算字段或列表项本身。复用整棵子树时还需扣除内部的字段和列表项。 */
        public void embedded(DataValue value, int depth) {
            if (DataTypes.OBJECT.equals(value.type()) || DataTypes.LIST.equals(value.type()))
                writeContainer(null, requireData(value).content(), depth);
        }

        @SuppressWarnings("unchecked")
        private void writeContainer(ByteBuf out, Object content, int depth) {
            int start = out == null ? 0 : out.writerIndex();
            if (content instanceof DataObject object) {
                writeObject(out, object, depth);
                if (out != null && out.writerIndex() - start > limits.objectBytes())
                    throw new IllegalArgumentException("对象长度超限");
            } else {
                writeList(out, (List<DataValue>) content, depth);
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
            for (Value value : fields.values()) if (value instanceof LocalValue<?>) count--;
            consume(count, depth, true);
            if (out != null) out.writeInt(count);
            for (var field : fields.entrySet()) {
                if (field.getValue() instanceof LocalValue<?>) continue;
                key(field.getKey());
                if (out != null) {
                    writeText(out, field.getKey());
                }
                try {
                    writeValue(out, (DataValue) field.getValue(), depth);
                } catch (IllegalArgumentException failure) {
                    throw new IllegalArgumentException(field.getKey() + " → 二进制 " + failure.getMessage(), failure);
                }
            }
        }

        private void writeList(ByteBuf out, List<DataValue> list, int depth) {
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

        private void writeValue(ByteBuf out, DataValue value, int depth) {
            if (value == null) {
                throw new IllegalArgumentException("字段和列表元素必须使用显式空值");
            }
            if (out == null) {
                embedded(value, depth + 1);
                return;
            }
            DataType type = value.type();
            DataCodecRegistry.checkType(type);
            writeText(out, type.id());
            out.writeInt(type.version());
            // 在同一缓冲区内写完整棵树，回填长度，避免为每个子对象单独编码。
            int sizeAt = out.writerIndex();
            out.writeInt(0);
            int start = out.writerIndex();
            if (DataTypes.OBJECT.equals(type) || DataTypes.LIST.equals(type)) {
                writeContainer(out, requireData(value).content(), depth + 1);
            } else {
                byte[] bytes = toBytes(value);
                if (DataTypes.NULL.equals(type) && bytes.length != 0)
                    throw new IllegalArgumentException("显式空值不能携带内容");
                out.writeBytes(bytes);
            }
            int size = out.writerIndex() - start;
            if (size > limits.valueBytes()) throw new IllegalArgumentException("字段长度超限");
            out.setInt(sizeAt, size);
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

        private List<DataValue> readList(ByteBuf in, int depth) {
            int count = in.readInt();
            consume(count, depth, false);
            // 未验证实际内容前，不能按报文声明的元素数分配。
            List<DataValue> list = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                list.add(readValue(in, depth));
            }
            return List.copyOf(list);
        }

        private DataValue readValue(ByteBuf in, int depth) {
            DataType type = new DataType(readText(in, limits.objectBytes()), in.readInt());
            DataCodecRegistry.checkType(type);
            ByteBuf body = readSlice(in, limits.valueBytes());
            if (DataTypes.OBJECT.equals(type) || DataTypes.LIST.equals(type)) {
                Object parsed = DataTypes.OBJECT.equals(type) ? readObject(body, depth + 1) : readList(body, depth + 1);
                requireEnd(body);
                return new org.blackhuhu.commandsystem.util.data_object.DataValue(type, parsed);
            }
            if (DataTypes.NULL.equals(type) && body.isReadable()) {
                throw new IllegalArgumentException("显式空值不能携带内容");
            }
            return fromBytes(type, ByteBufUtil.getBytes(body));
        }
    }
}

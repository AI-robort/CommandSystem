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
import org.blackhuhu.commandsystem.util.data_object.Builder;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 格式 1 使用大端序。对象头为 int 版本、两个 long 构成的 UUID 和 int 字段数。
 * 字段依次为 UTF-8 键、类型标识、int 类型版本和内容。字符串及内容均以 int 字节数开头。
 * 列表以 int 元素数开头，元素沿用字段格式，省略键。每次读写独享一份整树额度。
 */
public final class DataObjectCodec implements org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec {
    private final DataCodecRegistry registry;
    private final Limits limits;
    private final Codec<DataObject> structured;

    public DataObjectCodec(DataCodecRegistry registry, Limits limits) {
        if (limits == null || limits.objectBytes() <= 0 || limits.fields() <= 0 || limits.keyBytes() <= 0
                || limits.valueBytes() <= 0 || limits.depth() <= 0 || limits.elements() <= 0) {
            throw new IllegalArgumentException("所有数据限额必须为正数");
        }
        this.registry = Objects.requireNonNull(registry);
        this.limits = limits;
        this.structured = StructuredDataCodec.create(this);
        registry.bind(this);
    }

    @Override public DataCodecRegistry registry() {
        return registry;
    }

    @Override public Limits limits() { return limits; }
    @Override public int formatVersion() { return 1; }
    @Override public Codec<DataObject> structured() { return structured; }
    @Override public DataObject.Builder builder() { return new Builder(this); }

    @Override
    public DataObject fromMap(Map<String, ?> fields) {
        return builder().putAll(fields).build();
    }

    @Override
    public DataObject fromPaths(Map<String, ?> fields) {
        return builder().putPaths(fields).build();
    }

    public void key(String name) {
        if (name == null || name.isEmpty() || name.length() > limits.keyBytes()
                || Utf8.encodedLength(name) > limits.keyBytes()) {
            throw new IllegalArgumentException("字段名为空或超出 UTF-8 字节限额");
        }
    }

    /** 构建时只检查结构，不强制生成业务值的字节。 */
    public void validate(Map<String, Value> fields) {
        if (fields.size() > limits.fields()) throw new IllegalArgumentException("对象字段数超限");
        fields.keySet().forEach(this::key);
        new Traversal().writeFields(null, fields, 1);
    }

    @Override
    public byte[] encode(DataObject object) {
        if (object == null) {
            throw new IllegalArgumentException("对象不能为空");
        }
        return write(limits.objectBytes(), out -> new Traversal().writeObject(out, object, 1));
    }

    byte[] encodeList(List<DataValue> list) {
        return write(limits.valueBytes(), out -> new Traversal().writeList(out, list, 1));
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

    List<DataValue> decodeList(byte[] bytes) {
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
            if (DataTypes.OBJECT.equals(value.type())) {
                writeObject(null, registry.object(value), depth);
            } else if (DataTypes.LIST.equals(value.type())) {
                writeList(null, registry.list(value), depth);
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
            if (out != null) {
                UUID revision = object.revision();
                if (revision == null) {
                    throw new IllegalArgumentException("对象缺少快照标识");
                }
                out.writeInt(formatVersion()).writeLong(revision.getMostSignificantBits())
                        .writeLong(revision.getLeastSignificantBits());
            }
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
            // 同一份子容器字节可在多个对象间复用，仍按目标协议核对累计深度和元素数。
            if (DataTypes.OBJECT.equals(type) || DataTypes.LIST.equals(type)) {
                embedded(value, depth + 1);
            }
            byte[] bytes = value.bytes();
            if (bytes.length > limits.valueBytes() || DataTypes.NULL.equals(type) && bytes.length != 0
                    || DataTypes.OBJECT.equals(type) && bytes.length > limits.objectBytes()) {
                throw new IllegalArgumentException("字段长度非法");
            }
            out.writeInt(bytes.length).writeBytes(bytes);
        }

        private DataObject readObject(ByteBuf in, int depth) {
            if (in.readableBytes() > limits.objectBytes() || in.readInt() != formatVersion()) {
                throw new IllegalArgumentException("对象过大或不支持的对象格式版本");
            }
            UUID revision = new UUID(in.readLong(), in.readLong());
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
            return new org.blackhuhu.commandsystem.util.data_object.DataObject(DataObjectCodec.this, revision, fields);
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
                return registry.container(type, ByteBufUtil.getBytes(body, 0, body.capacity()), parsed);
            }
            if (DataTypes.NULL.equals(type) && body.isReadable()) {
                throw new IllegalArgumentException("显式空值不能携带内容");
            }
            return registry.fromBytes(type, ByteBufUtil.getBytes(body));
        }
    }
}

package org.blackhuhu.commandsystem.subsystem.data_object_type_register;

import com.google.common.base.Utf8;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.Value;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.api.data.codec.JavaDataCodec;
import org.blackhuhu.commandsystem.api.data.codec.LuaDataCodec;
import org.blackhuhu.commandsystem.api.data.codec.RegisterDataCodec;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;
import org.blackhuhu.commandsystem.util.data_object.ValueNode;
import org.blackhuhu.commandsystem.util.data_object.snapshot.BinarySnapshot;
import org.blackhuhu.commandsystem.util.data_object.value.ByteValue;
import org.blackhuhu.commandsystem.util.data_object.value.JavaValue;
import org.blackhuhu.commandsystem.util.data_object.snapshot.LuaSnapshot;
import org.squiddev.cobalt.*;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.blackhuhu.commandsystem.util.data_object.ValueContainer.of;
import static org.blackhuhu.commandsystem.util.data_object.ValueContainer.protocol;

/** 数值使用大端序，字符串使用 UTF-8。 */
public final class BuiltinCodecs {
    private BuiltinCodecs() {}

    private static ByteBuffer fixed(byte[] bytes, int length) {
        if (bytes.length != length) throw new IllegalArgumentException("非法数据长度，应为 " + length);
        return ByteBuffer.wrap(bytes);
    }

    public static String text(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("非法 UTF-8", e);
        }
    }

    public static byte[] utf8(String value) {
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(value)) throw new IllegalArgumentException("无效的字符串");
        return value.getBytes(StandardCharsets.UTF_8);
    }

    public static byte[] luaBytes(LuaValue value) {
        if (!(value instanceof LuaString text)) throw new IllegalArgumentException("需要 Lua 字符串");
        byte[] bytes = new byte[text.length()];
        text.copyTo(bytes, 0);
        return bytes;
    }

    private abstract static class Immutable<T> implements JavaDataCodec.Snapshotting<T> {
        @Override public T copy(T value) { return value; }
    }

    @Version("1.0.0")
    @RegisterDataCodec(id = "commandsystem:string", javaType = String.class)
    public static final class Text extends Immutable<String> implements LuaDataCodec {
        public byte[] encodeLua(LuaValue value) {
            byte[] bytes = luaBytes(value);
            text(bytes);
            return bytes;
        }
        public LuaValue decodeLua(byte[] bytes) {
            text(bytes);
            return LuaString.valueOf(bytes);
        }
        public Class<String> javaType() { return String.class; }
        public byte[] encodeJava(String value) { return utf8(value); }
        public String decodeJava(byte[] bytes) { return text(bytes); }
    }

    @Version("1.0.0")
    @RegisterDataCodec(id = "commandsystem:boolean", javaType = Boolean.class)
    public static final class Bool extends Immutable<Boolean> implements LuaDataCodec {
        public byte[] encodeLua(LuaValue value) {
            if (!(value instanceof LuaBoolean)) throw new IllegalArgumentException("需要 Lua 布尔值");
            return encodeJava(value.toBoolean());
        }
        public LuaValue decodeLua(byte[] bytes) { return ValueFactory.valueOf(decodeJava(bytes)); }
        public Class<Boolean> javaType() { return Boolean.class; }
        public byte[] encodeJava(Boolean value) { return new byte[]{(byte) (value ? 1 : 0)}; }
        public Boolean decodeJava(byte[] bytes) {
            int b = fixed(bytes, 1).get();
            if (b != 0 && b != 1) throw new IllegalArgumentException("非法布尔值");
            return b == 1;
        }
    }

    @Version("1.0.0")
    @RegisterDataCodec(id = "commandsystem:long", javaType = Long.class)
    public static final class Integer64 extends Immutable<Long> implements LuaDataCodec {
        public byte[] encodeLua(LuaValue value) {
            if (!(value instanceof LuaNumber)) throw new IllegalArgumentException("需要 Lua 整数");
            double n = value.toDouble();
            if (n < -0x1p63 || n >= 0x1p63 || n != (long) n) throw new IllegalArgumentException("Lua 整数超限或有小数");
            return encodeJava((long) n);
        }
        public LuaValue decodeLua(byte[] bytes) {
            long n = decodeJava(bytes);
            double d = n;
            if (d >= 0x1p63 || (long) d != n) throw new IllegalArgumentException("Lua 无法精确表示此整数");
            return ValueFactory.valueOf(d);
        }
        public Class<Long> javaType() { return Long.class; }
        public byte[] encodeJava(Long value) { return ByteBuffer.allocate(8).putLong(value).array(); }
        public Long decodeJava(byte[] bytes) { return fixed(bytes, 8).getLong(); }
    }

    @Version("1.0.0")
    @RegisterDataCodec(id = "commandsystem:double", javaType = Double.class)
    public static final class Float64 extends Immutable<Double> implements LuaDataCodec {
        public byte[] encodeLua(LuaValue value) {
            if (!(value instanceof LuaNumber)) throw new IllegalArgumentException("需要 Lua 数值");
            return encodeJava(value.toDouble());
        }
        public LuaValue decodeLua(byte[] bytes) { return ValueFactory.valueOf(decodeJava(bytes)); }
        public Class<Double> javaType() { return Double.class; }
        public byte[] encodeJava(Double value) { return ByteBuffer.allocate(8).putDouble(value).array(); }
        public Double decodeJava(byte[] bytes) { return fixed(bytes, 8).getDouble(); }
    }

    @Version("1.0.0")
    @RegisterDataCodec(id = "commandsystem:bytes", javaType = byte[].class)
    public static final class Bytes implements JavaDataCodec.Snapshotting<byte[]>, LuaDataCodec {
        public byte[] encodeLua(LuaValue value) { return luaBytes(value); }
        public LuaValue decodeLua(byte[] bytes) { return LuaString.valueOf(bytes); }
        public Class<byte[]> javaType() { return byte[].class; }
        public byte[] copy(byte[] value) { return value.clone(); }
        public byte[] encodeJava(byte[] value) { return value.clone(); }
        public byte[] decodeJava(byte[] bytes) { return bytes.clone(); }
    }

    @Version("1.0.0")
    @RegisterDataCodec(id = "commandsystem:uuid", javaType = UUID.class)
    public static final class Identifier extends Immutable<UUID> implements LuaDataCodec {
        public byte[] encodeLua(LuaValue value) { return encodeJava(UUID.fromString(text(luaBytes(value)))); }
        public LuaValue decodeLua(byte[] bytes) { return LuaString.valueOf(decodeJava(bytes).toString()); }
        public Class<UUID> javaType() { return UUID.class; }
        public byte[] encodeJava(UUID value) {
            return ByteBuffer.allocate(16).putLong(value.getMostSignificantBits()).putLong(value.getLeastSignificantBits()).array();
        }
        public UUID decodeJava(byte[] bytes) {
            ByteBuffer data = fixed(bytes, 16);
            return new UUID(data.getLong(), data.getLong());
        }
    }

    @Version("1.0.0")
    @RegisterDataCodec(id = "commandsystem:block_pos", javaType = BlockPos.class)
    public static final class Position implements JavaDataCodec.Snapshotting<BlockPos> {
        public Class<BlockPos> javaType() { return BlockPos.class; }
        public BlockPos copy(BlockPos value) { return value.immutable(); }
        public byte[] encodeJava(BlockPos value) {
            return ByteBuffer.allocate(12).putInt(value.getX()).putInt(value.getY()).putInt(value.getZ()).array();
        }
        public BlockPos decodeJava(byte[] bytes) {
            ByteBuffer data = fixed(bytes, 12);
            return new BlockPos(data.getInt(), data.getInt(), data.getInt());
        }
    }

    @Version("1.0.0")
    @RegisterDataCodec(id = "commandsystem:vec3", javaType = Vec3.class)
    public static final class Vector extends Immutable<Vec3> {
        public Class<Vec3> javaType() { return Vec3.class; }
        public byte[] encodeJava(Vec3 v) {
            return ByteBuffer.allocate(24).putDouble(v.x).putDouble(v.y).putDouble(v.z).array();
        }
        public Vec3 decodeJava(byte[] bytes) {
            ByteBuffer data = fixed(bytes, 24);
            return new Vec3(data.getDouble(), data.getDouble(), data.getDouble());
        }
    }

    @Version("1.0.0")
    @RegisterDataCodec(id = "commandsystem:resource_location", javaType = ResourceLocation.class)
    public static final class Resource extends Immutable<ResourceLocation> implements LuaDataCodec {
        public byte[] encodeLua(LuaValue value) { return encodeJava(decodeJava(luaBytes(value))); }
        public LuaValue decodeLua(byte[] bytes) { return LuaString.valueOf(decodeJava(bytes).toString()); }
        public Class<ResourceLocation> javaType() { return ResourceLocation.class; }
        public byte[] encodeJava(ResourceLocation value) { return utf8(value.toString()); }
        public ResourceLocation decodeJava(byte[] bytes) {
            String id = text(bytes);
            ResourceLocation value = ResourceLocation.tryParse(id);
            if (value == null || !id.equals(value.toString())) throw new IllegalArgumentException("无效资源键: " + id);
            return value;
        }
    }

    /** 限额只属于当前同步读写，最外层返回即清除，注册实例没有请求状态。 */
    private static final ThreadLocal<Budget> ACTIVE = new ThreadLocal<>();

    private static final class Budget {
        int depth;
        int remaining;
        Budget(int remaining) { this.remaining = remaining; }
    }

    private static <T> T nested(DataCodecRegistry registry, Supplier<T> operation) {
        Budget budget = ACTIVE.get();
        if (budget == null) {
            budget = new Budget(registry.limits().elements());
            ACTIVE.set(budget);
        }
        budget.depth++;
        try {
            if (budget.depth > registry.limits().depth()) throw new IllegalArgumentException("嵌套过深或循环引用");
            return operation.get();
        } finally {
            if (--budget.depth == 0) ACTIVE.remove();
        }
    }

    private static int count(int size, int bound) {
        Budget budget = ACTIVE.get();
        if (size < 0 || size > bound || size > budget.remaining) throw new IllegalArgumentException("字段或元素数量非法");
        budget.remaining -= size;
        return size;
    }

    private static byte[] write(DataCodecRegistry registry, int limit, Consumer<ByteBuf> operation) {
        return nested(registry, () -> {
            ByteBuf out = Unpooled.buffer(Math.min(256, limit), limit);
            try {
                operation.accept(out);
                return ByteBufUtil.getBytes(out);
            } catch (IndexOutOfBoundsException error) {
                throw new IllegalArgumentException("编码结果超出字节限额", error);
            } finally {
                out.release();
            }
        });
    }

    private static <T> T read(DataCodecRegistry registry, byte[] input, int limit, Function<ByteBuf, T> operation) {
        if (input == null || input.length > limit) throw new IllegalArgumentException("输入为空或超出字节限额");
        return nested(registry, () -> {
            ByteBuf in = Unpooled.wrappedBuffer(input);
            try {
                T result = operation.apply(in);
                if (in.isReadable()) throw new IllegalArgumentException("容器有多余字节");
                return result;
            } catch (IndexOutOfBoundsException error) {
                throw new IllegalArgumentException("数据被截断", error);
            } finally {
                in.release();
            }
        });
    }

    private static void writeText(ByteBuf out, String text, int limit) {
        int size = Utf8.encodedLength(text);
        if (size == 0 || size > limit) throw new IllegalArgumentException("名称为空或超限");
        out.writeInt(size);
        ByteBufUtil.reserveAndWriteUtf8(out, text, size);
    }

    private static ByteBuf slice(ByteBuf in, int limit) {
        int size = in.readInt();
        if (size < 0 || size > limit || size > in.readableBytes()) throw new IllegalArgumentException("字段长度非法");
        return in.readSlice(size);
    }

    private static String readText(ByteBuf in, int limit) {
        var text = slice(in, limit);
        if (!text.isReadable() || !ByteBufUtil.isText(text, StandardCharsets.UTF_8))
            throw new IllegalArgumentException("空名称或非法 UTF-8");
        return text.toString(StandardCharsets.UTF_8);
    }

    private static void writeValue(ByteBuf out, DataType type, ValueContainer value, DataCodecRegistry registry) {
        org.blackhuhu.commandsystem.util.data_object.codec.DataCodecRegistry.checkType(type);
        writeText(out, type.id(), registry.limits().objectBytes());
        out.writeInt(type.version());
        byte[] data = of(value.current()).encode(registry);
        out.writeInt(data.length).writeBytes(data);
    }

    private static ValueContainer readValue(ByteBuf in, DataCodecRegistry registry) {
        var type = new DataType(readText(in, registry.limits().objectBytes()), in.readInt());
        var bytes = ByteBufUtil.getBytes(slice(in, registry.limits().valueBytes()));
        if (DataTypes.OBJECT.equals(type))
            return of(JavaValue.container(null, type, registry.objectCodec().decode(bytes, registry)));
        if (DataTypes.LIST.equals(type))
            return of(JavaValue.container(null, type, registry.listCodec().decode(bytes, registry)));
        return of(fromBytes(registry, type, bytes));
    }

    @Version("1.0.0")
    @RegisterDataCodec(id = "commandsystem:object", javaType = DataObject.class)
    public static final class ObjectCodec implements DataCodecRegistry.Binary<DataObject> {
        @Override public byte[] encode(DataObject object, DataCodecRegistry registry) {
            if (object == null) throw new IllegalArgumentException("对象不能为空");
            return write(registry, registry.limits().objectBytes(), out -> {
                // 格式 1 保留原修订号的 16 字节。跳过未注册的原始字段后再回填数量。
                out.writeInt(1).writeZero(16);
                int offset = out.writerIndex();
                out.writeInt(0);
                int size = 0;
                var fields = object.values();
                if (!(object instanceof org.blackhuhu.commandsystem.util.data_object.DataObject)) {
                    if (fields.size() > registry.limits().fields()) throw new IllegalArgumentException("字段数超限");
                    var unique = new LinkedHashMap<>(fields);
                    if (unique.size() != fields.size()) throw new IllegalArgumentException("重复字段名");
                    fields = unique;
                }
                for (var entry : fields.entrySet()) {
                    var value = entry.getValue();
                    var type = protocol(registry, ValueNode.source(value.current()));
                    if (type == null) continue;
                    if (++size > registry.limits().fields()) throw new IllegalArgumentException("对象字段数超限");
                    count(1, 1);
                    writeText(out, entry.getKey(), registry.limits().keyBytes());
                    writeValue(out, type, value, registry);
                }
                out.setInt(offset, size);
            });
        }

        @Override public DataObject decode(byte[] bytes, DataCodecRegistry registry) {
            return read(registry, bytes, registry.limits().objectBytes(), in -> {
                if (in.readInt() != 1) throw new IllegalArgumentException("不支持的对象格式");
                in.skipBytes(16);
                int size = count(in.readInt(), registry.limits().fields());
                var fields = new LinkedHashMap<String, ValueContainer>();
                for (int i = 0; i < size; i++) {
                    String key = readText(in, registry.limits().keyBytes());
                    if (fields.containsKey(key)) throw new IllegalArgumentException("重复字段名 " + key);
                    fields.put(key, readValue(in, registry));
                }
                return new org.blackhuhu.commandsystem.util.data_object.DataObject(fields);
            });
        }
    }

    @Version("1.0.0")
    @RegisterDataCodec(id = "commandsystem:list", javaType = List.class)
    public static final class ListCodec implements DataCodecRegistry.Binary<List<ValueContainer>> {
        @Override public byte[] encode(List<ValueContainer> list, DataCodecRegistry registry) {
            return write(registry, registry.limits().valueBytes(), out -> {
                out.writeInt(count(list.size(), registry.limits().elements()));
                for (var item : list) writeValue(out, ValueNode.source(item.current()).type(), item, registry);
            });
        }

        @Override public List<ValueContainer> decode(byte[] bytes, DataCodecRegistry registry) {
            return read(registry, bytes, registry.limits().valueBytes(), in -> {
                int size = count(in.readInt(), registry.limits().elements());
                var list = new ArrayList<ValueContainer>();
                for (int i = 0; i < size; i++) list.add(readValue(in, registry));
                return List.copyOf(list);
            });
        }
    }

    /** 显式导入协议数据。普通 put 不使用这里的类型推断。 */
    public static DataObject fromMap(DataCodecRegistry registry, Map<String, ?> fields) {
        return (DataObject) ((JavaValue<?>) fromJava(registry, DataTypes.OBJECT, fields)).value();
    }

    public static Value fromJava(DataCodecRegistry registry, Object value) {
        switch (value) {
            case null -> {
                return fromBytes(registry, DataTypes.NULL, new byte[0]);
            }
            case ValueContainer field -> {
                return field.current();
            }
            case Value field -> {
                return field;
            }
            default -> {
            }
        }
        var type = registry.inferJavaType(value).orElseThrow(() ->
                new IllegalArgumentException("无法推断唯一的数据类型 " + value.getClass().getName()));
        return fromJava(registry, type, value);
    }

    public static Value fromJava(DataCodecRegistry registry, DataType type, Object value) {
        if (value == null || value instanceof Value || value instanceof ValueContainer || DataTypes.NULL.equals(type))
            throw new IllegalArgumentException("非法 Java 数据");
        if (DataTypes.OBJECT.equals(type) || DataTypes.LIST.equals(type))
            return nested(registry, () -> structure(registry, type, value));
        var expected = ((org.blackhuhu.commandsystem.util.data_object.codec.DataCodecRegistry) registry).javaType(type);
        Object actual = value;
        if (expected == Long.class && (value instanceof Integer || value instanceof Short || value instanceof Byte))
            actual = ((Number) value).longValue();
        else if (expected == Double.class && value instanceof Float f) actual = f.doubleValue();
        if (!expected.isInstance(actual)) throw new IllegalArgumentException("Java 类型不匹配 " + expected);
        return JavaValue.typed(type, actual);
    }

    private static Value structure(DataCodecRegistry registry, DataType type, Object value) {
        if (DataTypes.OBJECT.equals(type)) {
            var map = value instanceof DataObject data ? data.values() : value;
            if (!(map instanceof Map<?, ?> input)) throw new IllegalArgumentException("需要对象或字符串键 Map");
            count(input.size(), registry.limits().fields());
            var fields = new LinkedHashMap<String, ValueContainer>();
            for (var entry : input.entrySet()) {
                if (!(entry.getKey() instanceof String key) || key.isEmpty() || Utf8.encodedLength(key) > registry.limits().keyBytes())
                    throw new IllegalArgumentException("无效字段名");
                if (fields.putIfAbsent(key, element(registry, entry.getValue())) != null)
                    throw new IllegalArgumentException("重复字段名 " + key);
            }
            var object = value instanceof org.blackhuhu.commandsystem.util.data_object.DataObject managed
                    ? managed : new org.blackhuhu.commandsystem.util.data_object.DataObject(fields);
            return JavaValue.container(null, type, object);
        }
        if (!(value instanceof List<?> list)) throw new IllegalArgumentException("需要列表");
        count(list.size(), registry.limits().elements());
        var items = new ArrayList<ValueContainer>();
        for (Object item : list) items.add(element(registry, item));
        return JavaValue.container(null, type, items);
    }

    private static ValueContainer element(DataCodecRegistry registry, Object item) {
        if (!(item instanceof Value || item instanceof ValueContainer)) return of(fromJava(registry, item));
        var field = item instanceof ValueContainer existing ? existing : of((Value) item);
        ValueNode source = ValueNode.source(field.current());
        if (source.structured()) fromJava(registry, source.structure());
        return field;
    }

    public static ByteValue fromBytes(DataCodecRegistry registry, DataType type, byte[] bytes) {
        org.blackhuhu.commandsystem.util.data_object.codec.DataCodecRegistry.checkType(type);
        var snapshot = new BinarySnapshot(bytes, registry.limits().valueBytes());
        if (DataTypes.NULL.equals(type) && snapshot.size() != 0) throw new IllegalArgumentException("显式空值不能携带内容");
        Object parsed = null;
        if (DataTypes.OBJECT.equals(type)) parsed = registry.objectCodec().decode(snapshot.copy(), registry);
        if (DataTypes.LIST.equals(type)) parsed = registry.listCodec().decode(snapshot.copy(), registry);
        return new ByteValue(null, type, snapshot, parsed);
    }

    public static org.blackhuhu.commandsystem.util.data_object.value.LuaValue fromLua(
            DataCodecRegistry registry, DataType type, LuaValue value) {
        org.blackhuhu.commandsystem.util.data_object.codec.DataCodecRegistry.checkType(type);
        if (value == null || value.isNil() != DataTypes.NULL.equals(type))
            throw new IllegalArgumentException("Lua 类型冲突 " + type);
        var snapshot = new LuaSnapshot(value, registry.limits());
        Object parsed = null;
        if (DataTypes.OBJECT.equals(type) || DataTypes.LIST.equals(type))
            parsed = readTable(registry, type, snapshot.copy());
        return new org.blackhuhu.commandsystem.util.data_object.value.LuaValue(null, type, snapshot, parsed);
    }

    private static Object readTable(DataCodecRegistry registry, DataType type, LuaValue input) {
        if (!(input instanceof LuaTable table)) throw new IllegalArgumentException("需要 Lua 表");
        var fields = new LinkedHashMap<String, ValueContainer>();
        var items = new ArrayList<ValueContainer>();
        try {
            LuaValue key = Constants.NIL;
            int size = 0;
            while (true) {
                var entry = table.next(key);
                key = entry.first();
                if (key.isNil()) break;
                size++;
                if (DataTypes.LIST.equals(type)) {
                    if (!(key instanceof LuaInteger) || key.toInteger() < 1) throw new IllegalArgumentException("非法列表下标");
                } else {
                    String name = text(luaBytes(key));
                    if (size > registry.limits().fields() || Utf8.encodedLength(name) > registry.limits().keyBytes())
                        throw new IllegalArgumentException("Lua 字段超限");
                    fields.put(name, luaElement(registry, entry.arg(2)));
                }
            }
            if (DataTypes.OBJECT.equals(type)) return new org.blackhuhu.commandsystem.util.data_object.DataObject(fields);
            for (int i = 1; i <= size; i++) items.add(luaElement(registry, table.rawget(i)));
            return List.copyOf(items);
        } catch (LuaError error) {
            throw new IllegalArgumentException("Lua 表读取失败", error);
        }
    }

    private static ValueContainer luaElement(DataCodecRegistry registry, LuaValue value) {
        DataType type = switch (value) {
            case LuaBoolean ignored -> DataTypes.BOOLEAN;
            case LuaInteger ignored -> DataTypes.LONG;
            case LuaNumber ignored -> DataTypes.DOUBLE;
            case LuaString ignored -> DataTypes.STRING;
            case LuaTable table -> table.rawget(1).isNil() ? DataTypes.OBJECT : DataTypes.LIST;
            default -> throw new IllegalArgumentException("无法推断 Lua 类型 " + value.typeName());
        };
        return of(fromLua(registry, type, value));
    }

    public static LuaSnapshot luaStructure(DataCodecRegistry registry, Object structure) {
        return nested(registry, () -> {
            var result = new LuaTable();
            try {
                if (structure instanceof DataObject object) {
                    var fields = object.values();
                    count(fields.size(), registry.limits().fields());
                    for (var entry : fields.entrySet()) {
                        var field = entry.getValue();
                        if (protocol(registry, ValueNode.source(field.current())) != null)
                            result.rawset(LuaString.valueOf(utf8(entry.getKey())), of(field.current()).readLua(registry));
                    }
                } else {
                    var list = (List<?>) structure;
                    count(list.size(), registry.limits().elements());
                    int index = 1;
                    for (var item : list)
                        result.rawset(index++, of(((ValueContainer) item).current()).readLua(registry));
                }
                return new LuaSnapshot(result, registry.limits());
            } catch (LuaError error) {
                throw new IllegalArgumentException("Lua 表写入失败", error);
            }
        });
    }
}

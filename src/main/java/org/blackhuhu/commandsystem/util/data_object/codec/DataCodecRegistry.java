package org.blackhuhu.commandsystem.util.data_object.codec;

import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.common.util.Lazy;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.data.LocalValue;
import org.blackhuhu.commandsystem.api.data.Value;
import org.blackhuhu.commandsystem.api.data.codec.JavaDataCodec;
import org.blackhuhu.commandsystem.api.data.codec.LuaDataCodec;
import org.blackhuhu.commandsystem.util.data_object.binary.BinarySnapshot;
import org.blackhuhu.commandsystem.util.data_object.java.JavaContainers;
import org.blackhuhu.commandsystem.util.data_object.lua.LuaContainers;
import org.blackhuhu.commandsystem.util.data_object.lua.LuaSnapshot;
import org.squiddev.cobalt.Constants;
import org.squiddev.cobalt.LuaValue;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import static org.blackhuhu.commandsystem.util.data_object.DataTypes.*;

/** 单个逻辑端的编解码索引。装配阶段单线程写入，freeze 后并发只读。 */
public final class DataCodecRegistry implements org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry {
    public static final DataObjectCodec.Limits DEFAULT_LIMITS =
            new DataObjectCodec.Limits(16 << 20, 16_384, 1024, 8 << 20, 64, 100_000);

    private record JavaBinding(Class<?> javaType, Lazy<? extends JavaDataCodec<?>> factory) {
        JavaDataCodec<?> codec() {
            JavaDataCodec<?> codec = factory.get();
            if (codec.javaType() != javaType) throw new IllegalArgumentException("编解码器声明的 Java 类型不匹配 " + javaType);
            return codec;
        }
    }

    private final Map<DataType, Lazy<? extends LuaDataCodec>> lua = new HashMap<>();
    private final Map<DataType, JavaBinding> java = new HashMap<>();
    private final Map<DataType, Class<?>> types = new HashMap<>();
    private final Set<DataType> defaults = new HashSet<>();
    private final Map<Class<?>, DataType> inferred = new HashMap<>();
    private DataObjectCodec codec;
    private volatile boolean frozen;

    void bind(DataObjectCodec codec) {
        if (this.codec != null) throw new IllegalStateException("该索引已绑定对象协议");
        this.codec = codec;
    }

    public DataObjectCodec codec() {
        if (!frozen) throw new IllegalStateException("请先发布编解码索引");
        return codec;
    }

    public static void checkType(DataType type) {
        if (type == null || type.id() == null || type.version() <= 0) throw new IllegalArgumentException("无效的数据类型或版本");
        String id = type.id();
        int colon = id.indexOf(':');
        if (colon <= 0 || colon == id.length() - 1 || ResourceLocation.tryParse(id) == null) {
            throw new IllegalArgumentException("无效的类型键 " + id);
        }
    }

    private void writable(DataType type) {
        if (frozen) throw new IllegalStateException("编解码索引已发布");
        checkType(type);
        if (structural(type)) throw new IllegalArgumentException("对象协议保留类型 " + type);
    }

    @Override public void registerJava(DataType type, JavaDataCodec<?> codec) {
        registerLazyJava(type, codec.javaType(), Lazy.of(() -> codec));
    }

    /** 从注册类的泛型声明建立索引，发布和推断阶段都不调用构造器。 */
    public void registerLazyJava(DataType type, Class<?> javaType, Lazy<? extends JavaDataCodec<?>> factory) {
        writable(type);
        if (LocalValue.class.isAssignableFrom(javaType)) throw new IllegalArgumentException("不能登记本地引用");
        bindType(type, javaType);
        var binding = new JavaBinding(Objects.requireNonNull(javaType), Objects.requireNonNull(factory));
        if (java.putIfAbsent(type, binding) != null) throw new IllegalArgumentException("重复的 Java 转换 " + type);
    }

    @Override public void registerLua(DataType type, LuaDataCodec codec) {
        Objects.requireNonNull(codec);
        registerLazyLua(type, Lazy.of(() -> codec));
    }

    public void registerLazyLua(DataType type, Lazy<? extends LuaDataCodec> factory) {
        writable(type);
        if (lua.putIfAbsent(type, Objects.requireNonNull(factory)) != null)
            throw new IllegalArgumentException("重复的 Lua 转换 " + type);
    }

    private void bindType(DataType type, Class<?> javaType) {
        var prior = types.putIfAbsent(type, Objects.requireNonNull(javaType));
        if (prior != null && prior != javaType) throw new IllegalArgumentException("同一数据类型的 Java 类型不同 " + type);
    }

    @Override public void setJavaDefault(DataType type) {
        writable(type);
        if (!types.containsKey(type)) throw new IllegalArgumentException("Java 转换尚未登记 " + type);
        defaults.add(type);
    }

    @Override public void freeze() {
        if (frozen) throw new IllegalStateException("编解码索引已发布");
        Map<Class<?>, DataType> unique = new HashMap<>();
        Set<Class<?>> ambiguous = new HashSet<>();
        for (var entry : types.entrySet()) {
            Class<?> key = entry.getValue();
            if (unique.putIfAbsent(key, entry.getKey()) != null) ambiguous.add(key);
        }
        for (var key : ambiguous) unique.put(key, null);
        for (DataType type : defaults) {
            Class<?> key = types.get(type);
            DataType previous = unique.put(key, type);
            if (previous != null && !previous.equals(type)) throw new IllegalArgumentException("多个默认表示 " + key);
        }
        inferred.putAll(unique);
        if (codec == null) new DataObjectCodec(this, DEFAULT_LIMITS);
        frozen = true;
    }

    @Override public boolean hasJava(DataType type) {
        codec();
        return structural(type) || java.containsKey(type);
    }

    @Override public boolean hasLua(DataType type) {
        codec();
        return structural(type) || lua.containsKey(type);
    }

    @Override public Optional<DataType> inferJavaType(Object value) {
        codec();
        if (value == null || value instanceof LocalValue<?>) return Optional.empty();
        if (value instanceof DataValue field) return Optional.of(field.type());
        Class<?> key = value.getClass();
        if (!inferred.containsKey(key)) {
            if (value instanceof Map || value instanceof DataObject) return Optional.of(OBJECT);
            if (value instanceof List) return Optional.of(LIST);
            if (value instanceof Byte || value instanceof Short || value instanceof Integer) key = Long.class;
            if (value instanceof Float) key = Double.class;
        }
        return Optional.ofNullable(inferred.get(key));
    }

    public DataType infer(Object value) {
        return inferJavaType(value).orElseThrow(() -> new IllegalArgumentException(
                "没有唯一的 Java → 二进制类型 " + (value == null ? "null" : value.getClass().getName())));
    }

    @Override public DataValue fromJava(Object value) {
        codec();
        if (value instanceof DataValue field) return field;
        return fromJava(infer(value), value);
    }

    @Override public org.blackhuhu.commandsystem.util.data_object.DataValue fromJava(DataType type, Object value) {
        codec();
        checkType(type);
        if (value == null || value instanceof Value || NULL.equals(type)) throw new IllegalArgumentException("非法 Java 数据");
        if (OBJECT.equals(type) || LIST.equals(type)) return new JavaContainers(this).convert(type, value);
        try {
            return new org.blackhuhu.commandsystem.util.data_object.DataValue(this, type, null, binary(encode(javaCodec(type), value)), null);
        } catch (RuntimeException error) {
            throw conversion(type, "Java → 二进制", error);
        }
    }

    private BinarySnapshot binary(byte[] bytes) {
        return new BinarySnapshot(bytes, codec.limits().valueBytes());
    }

    @Override public org.blackhuhu.commandsystem.util.data_object.DataValue fromBytes(DataType type, byte[] bytes) {
        codec();
        checkType(type);
        var snapshot = binary(bytes);
        if (NULL.equals(type) && bytes.length != 0) throw new IllegalArgumentException("空值不能携带内容");
        Object structure = OBJECT.equals(type) ? codec.decode(snapshot.copy())
                : LIST.equals(type) ? codec.decodeList(snapshot.copy()) : null;
        return new org.blackhuhu.commandsystem.util.data_object.DataValue(this, type, structure, snapshot, null);
    }

    @Override public org.blackhuhu.commandsystem.util.data_object.DataValue fromLua(DataType type, LuaValue value) {
        codec();
        checkType(type);
        if (value == null || value.isNil() != NULL.equals(type)) throw new IllegalArgumentException("Lua 类型冲突 " + type);
        var snapshot = new LuaSnapshot(value, codec.limits());
        Object structure = null;
        if (OBJECT.equals(type) || LIST.equals(type)) {
            structure = new LuaContainers(this).read(type, snapshot.copy());
        }
        return new org.blackhuhu.commandsystem.util.data_object.DataValue(this, type, structure, null, snapshot);
    }

    /** 同端嵌套沿用原字段的索引。显式交给另一端转换时只传递协议内容。 */
    public DataCodecRegistry ownerOf(DataValue value) {
        return value instanceof org.blackhuhu.commandsystem.util.data_object.DataValue field ? field.registry() : this;
    }

    private org.blackhuhu.commandsystem.util.data_object.DataValue localField(DataValue value) {
        if (value instanceof org.blackhuhu.commandsystem.util.data_object.DataValue field && field.registry() == this) return field;
        return fromBytes(value.type(), value.bytes());
    }

    @Override public <J> J toJava(DataValue value, Class<J> expectedType) {
        codec();
        var field = localField(value);
        if (field.isNull()) throw new IllegalArgumentException("不能将显式空值读为 Java 对象");
        return coerce(expectedType, field.javaValue());
    }

    @Override public LuaValue toLua(DataValue value) {
        codec();
        return localField(value).luaValue();
    }

    private static <T> T coerce(Class<T> type, Object value) {
        if (type == Long.class && (value instanceof Byte || value instanceof Short || value instanceof Integer)) {
            value = ((Number) value).longValue();
        } else if (type == Double.class && value instanceof Float f) value = f.doubleValue();
        if (!type.isInstance(value)) throw new IllegalArgumentException("Java 输入类型不匹配 " + type);
        return type.cast(value);
    }

    private JavaDataCodec<?> javaCodec(DataType type) {
        var binding = java.get(type);
        if (binding == null) throw new IllegalArgumentException("缺少 Java 与二进制的转换 " + type);
        return binding.codec();
    }

    private static <T> byte[] encode(JavaDataCodec<T> encoder, Object value) {
        return encoder.encodeJava(coerce(encoder.javaType(), value));
    }

    private LuaDataCodec luaCodec(DataType type) {
        var binding = lua.get(type);
        if (binding == null) throw new IllegalArgumentException("缺少 Lua 编解码器 " + type);
        return binding.get();
    }

    private static IllegalArgumentException conversion(DataType type, String target, RuntimeException error) {
        return new IllegalArgumentException(type + " " + target + " 转换失败，" + error.getMessage(), error);
    }

    public Object decodeJava(DataType type, byte[] bytes) {
        try {
            var decoder = javaCodec(type);
            return Objects.requireNonNull(decoder.javaType().cast(decoder.decodeJava(bytes)));
        } catch (RuntimeException error) {
            throw conversion(type, "二进制 → Java", error);
        }
    }

    public LuaValue decodeLua(DataType type, byte[] bytes) {
        if (NULL.equals(type)) return Constants.NIL;
        try {
            var decoded = luaCodec(type).decodeLua(bytes);
            if (decoded == null || decoded.isNil()) throw new IllegalArgumentException("缺少 Lua 数据");
            return decoded;
        } catch (RuntimeException error) {
            throw conversion(type, "二进制 → Lua", error);
        }
    }

    public BinarySnapshot encodeLua(DataType type, LuaValue value) {
        if (NULL.equals(type)) return binary(new byte[0]);
        try {
            return binary(luaCodec(type).encodeLua(value));
        } catch (RuntimeException error) {
            throw conversion(type, "Lua → 二进制", error);
        }
    }

    @SuppressWarnings("unchecked")
    public BinarySnapshot encodeStructure(DataType type, Object structure) {
        if (OBJECT.equals(type)) return binary(codec.encode((DataObject) structure));
        return binary(codec.encodeList((List<DataValue>) structure));
    }

    public LuaValue structureToLua(Object structure) { return new LuaContainers(this).write(structure); }

    public DataValue nullValue() { return fromBytes(NULL, new byte[0]); }

    public org.blackhuhu.commandsystem.util.data_object.DataValue container(DataType type, byte[] bytes, Object parsed) {
        return new org.blackhuhu.commandsystem.util.data_object.DataValue(this, type, parsed,
                bytes == null ? null : binary(bytes), null);
    }

    public DataObject object(Value value) {
        if (!(value instanceof DataValue field) || !OBJECT.equals(field.type()))
            throw new IllegalArgumentException("需要子对象");
        return ownerOf(field).toJava(field, DataObject.class);
    }

    @SuppressWarnings("unchecked")
    public List<DataValue> list(Value value) {
        if (!(value instanceof DataValue field) || !LIST.equals(field.type()))
            throw new IllegalArgumentException("需要列表");
        return ownerOf(field).toJava(field, List.class);
    }
}

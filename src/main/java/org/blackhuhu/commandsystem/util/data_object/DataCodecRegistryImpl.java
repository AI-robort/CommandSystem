package org.blackhuhu.commandsystem.util.data_object;

import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.common.util.Lazy;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.data.codec.JavaDataCodec;
import org.blackhuhu.commandsystem.api.data.codec.LuaDataCodec;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_value.LuaValues;
import org.squiddev.cobalt.*;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import static org.blackhuhu.commandsystem.util.data_object.DataTypes.*;

/** 单个逻辑端的编解码索引。装配阶段单线程写入，freeze 后并发只读。 */
public final class DataCodecRegistryImpl implements DataCodecRegistry {
    public static final DataObjectCodec.Limits DEFAULT_LIMITS =
            new DataObjectCodec.Limits(16 << 20, 16_384, 1024, 8 << 20, 64, 100_000);

    private record JavaBinding(Class<?> javaType, Lazy<? extends JavaDataCodec<?>> factory) {
        JavaDataCodec<?> codec() {
            JavaDataCodec<?> codec = factory.get();
            if (codec.javaType() != javaType) throw new IllegalArgumentException("编解码器声明的 Java 类型不匹配 " + javaType);
            return codec;
        }
    }

    private final Map<DataType, JavaBinding> java = new HashMap<>();
    private record LuaBinding(Class<?> javaType, Lazy<? extends LuaDataCodec<?>> factory) {
        LuaDataCodec<?> codec() {
            var codec = factory.get();
            if (codec.javaType() != javaType) throw new IllegalArgumentException("Lua 转换器声明类型不一致 " + javaType);
            return codec;
        }
    }

    private final Map<DataType, LuaBinding> lua = new HashMap<>();
    private final Map<DataType, Class<?>> types = new HashMap<>();
    private final Set<DataType> defaults = new HashSet<>();
    private final Map<Class<?>, DataType> inferred = new HashMap<>();
    private DataObjectCodecImpl codec;
    private volatile boolean frozen;

    void bind(DataObjectCodecImpl codec) {
        if (this.codec != null) throw new IllegalStateException("该索引已绑定对象协议");
        this.codec = codec;
    }

    DataObjectCodecImpl codec() {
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
        bindType(type, javaType);
        var binding = new JavaBinding(Objects.requireNonNull(javaType), Objects.requireNonNull(factory));
        if (java.putIfAbsent(type, binding) != null) throw new IllegalArgumentException("重复的 Java 转换 " + type);
    }

    private void bindType(DataType type, Class<?> javaType) {
        var prior = types.putIfAbsent(type, Objects.requireNonNull(javaType));
        if (prior != null && prior != javaType) throw new IllegalArgumentException("两组转换的 Java 类型不同 " + type);
    }

    @Override public void registerLua(DataType type, LuaDataCodec<?> codec) {
        registerLazyLua(type, codec.javaType(), Lazy.of(() -> codec));
    }

    public void registerLazyLua(DataType type, Class<?> javaType, Lazy<? extends LuaDataCodec<?>> factory) {
        writable(type);
        bindType(type, javaType);
        if (lua.putIfAbsent(type, new LuaBinding(javaType, Objects.requireNonNull(factory))) != null)
            throw new IllegalArgumentException("重复的 Lua 转换 " + type);
    }

    @Override public boolean hasLua(DataType type) {
        codec();
        return structural(type) || lua.containsKey(type);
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
        if (codec == null) new DataObjectCodecImpl(this, DEFAULT_LIMITS);
        frozen = true;
    }

    @Override public boolean hasJava(DataType type) {
        codec();
        return structural(type) || java.containsKey(type);
    }

    @Override public Optional<DataType> inferJavaType(Object value) {
        codec();
        if (value == null) return Optional.empty();
        if (value instanceof DataValueImpl field) {
            if (field.declared() != null) return Optional.of(field.declared());
            value = field.javaValue();
        } else if (value instanceof DataValue data) return Optional.of(data.type());
        Class<?> key = value.getClass();
        if (!inferred.containsKey(key)) {
            if (value instanceof Map || value instanceof DataObject) return Optional.of(OBJECT);
            if (value instanceof List) return Optional.of(LIST);
            if (value instanceof Byte || value instanceof Short || value instanceof Integer) key = Long.class;
            if (value instanceof Float) key = Double.class;
        }
        return Optional.ofNullable(inferred.get(key));
    }

    static DataType shape(DataValue field) {
        return field instanceof DataValueImpl v ? v.declared() : field.type();
    }

    @Override public DataValue fromJava(Object value) {
        codec();
        if (value instanceof DataValue field) return field;
        if (value instanceof Map || value instanceof DataObject || value instanceof List)
            return new JavaContainers(this).convert(value instanceof List ? LIST : OBJECT, value);
        return local(null, value);
    }

    @Override public DataValue fromJava(DataType type, Object value) {
        codec();
        checkType(type);
        if (OBJECT.equals(type) || LIST.equals(type)) return new JavaContainers(this).convert(type, value);
        if (NULL.equals(type)) throw new IllegalArgumentException("请用 putNull 写入显式空值");
        return local(type, value);
    }

    private DataValue local(DataType type, Object value) {
        if (value == null || value instanceof DataValue) throw new IllegalArgumentException("非法 Java 值");
        if (value instanceof byte[] bytes) value = checked(bytes);
        if (value instanceof String text && com.google.common.base.Utf8.encodedLength(text) > codec.limits().valueBytes())
            throw new IllegalArgumentException("字段超出字节限额");
        return new DataValueImpl(this, type, value, null, null);
    }

    private byte[] checked(byte[] bytes) {
        if (bytes == null || bytes.length > codec.limits().valueBytes())
            throw new IllegalArgumentException("字段编码为空或超限");
        return bytes.clone();
    }

    @Override public DataValue fromBytes(DataType type, byte[] bytes) {
        codec();
        checkType(type);
        byte[] data = checked(bytes);
        if (NULL.equals(type) && data.length != 0) throw new IllegalArgumentException("空值不能携带内容");
        Object object = OBJECT.equals(type) ? codec.decode(data) : LIST.equals(type) ? codec.decodeList(data) : null;
        return new DataValueImpl(this, type, object, null, data);
    }

    @Override public DataValue fromLua(DataType type, LuaValue value) {
        codec();
        checkType(type);
        LuaValue copy = LuaData.copy(value);
        if (NULL.equals(type) != copy.isNil()) throw new IllegalArgumentException("Lua nil 与字段类型不符");
        if ((OBJECT.equals(type) || LIST.equals(type)) && !(copy instanceof LuaTable))
            throw new IllegalArgumentException("结构类型需要 Lua 表");
        return new DataValueImpl(this, type, null, copy, null);
    }

    /** 按原字段所属的映射读取嵌套数据。显式交给另一份注册表转换仍需走协议。 */
    DataCodecRegistryImpl ownerOf(DataValue value) {
        return value instanceof DataValueImpl field ? field.registry : this;
    }

    private DataValueImpl localField(DataValue field) {
        if (field instanceof DataValueImpl v && v.registry == this) return v;
        return (DataValueImpl) fromBytes(field.type(), field.bytes());
    }

    @Override public <J> J toJava(DataValue value, Class<J> expectedType) {
        codec();
        DataValueImpl field = localField(value);
        if (field.isNull()) throw new IllegalArgumentException("不能将显式空值读为 Java 对象");
        Object decoded = field.javaValue();
        if (!expectedType.isInstance(decoded)) decoded = coerce(expectedType, decoded);
        if (field.readOnly) decoded = isolate(field, decoded);
        else if (decoded instanceof byte[] bytes) decoded = bytes.clone();
        return expectedType.cast(decoded);
    }

    Object isolate(DataValueImpl field, Object value) {
        if (value instanceof byte[] bytes) return bytes.clone();
        if (value instanceof String || value instanceof Boolean || value instanceof Long || value instanceof Integer
                || value instanceof Short || value instanceof Byte || value instanceof Double || value instanceof Float
                || value instanceof java.util.UUID || value instanceof ResourceLocation
                || DataTypes.OBJECT.equals(field.declared()) || DataTypes.LIST.equals(field.declared())) return value;
        var binding = java.get(field.type());
        if (binding != null && binding.codec() instanceof JavaDataCodec.Snapshotting<?> safe) return copy(safe, value);
        throw new IllegalArgumentException("无法隔离发布字段 " + value.getClass().getName());
    }

    private static <T> T copy(JavaDataCodec.Snapshotting<T> safe, Object value) {
        return Objects.requireNonNull(safe.copy(safe.javaType().cast(value)));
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

    private JavaDataCodec<?> binary(DataType type) {
        var binding = java.get(type);
        if (binding == null) throw new IllegalArgumentException("缺少 Java 与二进制的转换 " + type);
        return binding.codec();
    }

    private LuaDataCodec<?> script(DataType type) {
        var binding = lua.get(type);
        if (binding == null) throw new IllegalArgumentException("缺少 Java 与 Lua 的转换 " + type);
        return binding.codec();
    }

    private static <T> byte[] encode(JavaDataCodec<T> encoder, Object value) {
        return encoder.encodeJava(coerce(encoder.javaType(), value));
    }

    @SuppressWarnings("unchecked")
    byte[] encodeBinary(DataType type, Object value) {
        if (OBJECT.equals(type)) return checked(codec.encode((DataObject) value));
        if (LIST.equals(type)) return checked(codec.encodeList((List<DataValue>) value));
        if (NULL.equals(type)) return new byte[0];
        return checked(encode(binary(type), value));
    }

    Object decodeBinary(DataType type, byte[] bytes) {
        if (OBJECT.equals(type)) return codec.decode(bytes);
        if (LIST.equals(type)) return codec.decodeList(bytes);
        return binary(type).decodeJava(bytes.clone());
    }

    private static <T> LuaValue encode(LuaDataCodec<T> encoder, Object value) {
        return LuaData.copy(encoder.toLua(coerce(encoder.javaType(), value)));
    }

    LuaValue encodeLua(DataType type, Object value) {
        if (!structural(type)) return encode(script(type), value);
        LuaTable table = new LuaTable();
        if (value instanceof DataObject object) {
            for (var entry : object.values().entrySet()) {
                try {
                    table.rawset(LuaValues.toValue(entry.getKey()), ownerOf(entry.getValue()).toLua(entry.getValue()));
                } catch (LuaError | IllegalArgumentException error) {
                    throw new IllegalArgumentException(entry.getKey() + " → Lua " + error.getMessage(), error);
                }
            }
        } else if (value instanceof List<?> list) {
            int i = 1;
            for (Object item : list) {
                try { table.rawset(i, ownerOf((DataValue) item).toLua((DataValue) item)); }
                catch (IllegalArgumentException error) { throw new IllegalArgumentException("[" + i + "] → Lua " + error.getMessage(), error); }
                i++;
            }
        }
        return table;
    }

    Object decodeLua(DataType type, LuaValue value) {
        if (!structural(type)) return script(type).fromLua(LuaData.copy(value));
        try {
            Object source = LuaValues.toObject(value);
            if (OBJECT.equals(type) && source instanceof List<?> list && list.isEmpty()) source = Map.of();
            return ((DataValueImpl) fromJava(type, source)).javaValue();
        } catch (LuaError e) {
            throw new IllegalArgumentException("无法还原 Lua 数据 " + type, e);
        }
    }

    DataValue raw(DataType type, byte[] bytes) { return fromBytes(type, bytes); }
    DataValue nullValue() { return fromBytes(NULL, new byte[0]); }

    DataValue container(DataType type, byte[] bytes, Object parsed) {
        return new DataValueImpl(this, type, parsed, null, bytes);
    }

    DataObject object(DataValue value) {
        if (!OBJECT.equals(shape(value))) throw new IllegalArgumentException("需要子对象");
        return ownerOf(value).toJava(value, DataObject.class);
    }

    @SuppressWarnings("unchecked")
    List<DataValue> list(DataValue value) {
        if (!LIST.equals(shape(value))) throw new IllegalArgumentException("需要列表");
        return ownerOf(value).toJava(value, List.class);
    }
}

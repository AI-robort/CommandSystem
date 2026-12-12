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
import org.squiddev.cobalt.Constants;
import org.squiddev.cobalt.LuaTable;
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
public final class DataCodecRegistryImpl implements DataCodecRegistry<LuaValue> {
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
    private final Map<DataType, Lazy<? extends LuaDataCodec<LuaValue>>> lua = new HashMap<>();
    private final Set<DataType> defaults = new HashSet<>();
    private final Map<Class<?>, DataType> inferred = new HashMap<>();
    private final LuaProjection projection = new LuaProjection(this);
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
        var binding = new JavaBinding(Objects.requireNonNull(javaType), Objects.requireNonNull(factory));
        if (java.putIfAbsent(type, binding) != null) throw new IllegalArgumentException("重复的 Java 转换 " + type);
    }

    @Override public void registerLua(DataType type, LuaDataCodec<LuaValue> codec) {
        Objects.requireNonNull(codec);
        registerLazyLua(type, Lazy.of(() -> codec));
    }

    public void registerLazyLua(DataType type, Lazy<? extends LuaDataCodec<LuaValue>> factory) {
        writable(type);
        if (lua.putIfAbsent(type, Objects.requireNonNull(factory)) != null) {
            throw new IllegalArgumentException("重复的 Lua 转换 " + type);
        }
    }

    @Override public void setJavaDefault(DataType type) {
        writable(type);
        if (!java.containsKey(type)) throw new IllegalArgumentException("Java 转换尚未登记 " + type);
        defaults.add(type);
    }

    @Override public void freeze() {
        if (frozen) throw new IllegalStateException("编解码索引已发布");
        Map<Class<?>, DataType> unique = new HashMap<>();
        Set<Class<?>> ambiguous = new HashSet<>();
        for (var entry : java.entrySet()) {
            Class<?> key = entry.getValue().javaType();
            if (unique.putIfAbsent(key, entry.getKey()) != null) ambiguous.add(key);
        }
        for (var key : ambiguous) unique.put(key, null);
        for (DataType type : defaults) {
            Class<?> key = java.get(type).javaType();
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

    @Override public boolean hasLua(DataType type) {
        codec();
        return structural(type) || lua.containsKey(type);
    }

    /** 宿主签名校验只查已发布的类型索引，不为探测类型而构造样例值或转换器。 */
    public boolean supportsLuaBinding(Class<?> javaType) {
        codec();
        DataType type = inferred.get(javaType);
        return type != null && hasLua(type);
    }

    @Override public Optional<DataType> inferJavaType(Object value) {
        codec();
        if (value == null) return Optional.empty();
        if (value instanceof DataValue data) return Optional.of(data.type());
        Class<?> key = value.getClass();
        if (!inferred.containsKey(key)) {
            if (value instanceof Map || value instanceof DataObject) return Optional.of(OBJECT);
            if (value instanceof List) return Optional.of(LIST);
            if (value instanceof Byte || value instanceof Short || value instanceof Integer) key = Long.class;
            if (value instanceof Float) key = Double.class;
        }
        return Optional.ofNullable(inferred.get(key));
    }

    @Override public DataValue fromJava(Object value) {
        codec();
        if (value instanceof DataValue data) return data;
        DataType type = inferJavaType(value).orElseThrow(() -> new IllegalArgumentException(
                "无唯一 Java 类型映射 " + (value == null ? "null" : value.getClass().getName())));
        return fromJava(type, value);
    }

    @Override public DataValue fromJava(DataType type, Object value) {
        codec();
        checkType(type);
        if (value == null) throw new IllegalArgumentException("请用 putNull 写入显式空值");
        if (OBJECT.equals(type) || LIST.equals(type)) return new JavaContainers(this).convert(type, value);
        JavaBinding binding = java.get(type);
        if (binding == null) throw new IllegalArgumentException("没有 Java 转换 " + type);
        if (binding.javaType == Long.class && (value instanceof Integer || value instanceof Short || value instanceof Byte)) {
            value = ((Number) value).longValue();
        } else if (binding.javaType == Double.class && value instanceof Float f) {
            value = f.doubleValue();
        }
        if (!binding.javaType.isInstance(value)) throw new IllegalArgumentException("Java 输入类型不匹配 " + type);
        if (BYTES.equals(type) && value instanceof byte[] bytes && bytes.length > codec.limits().valueBytes()
                || STRING.equals(type) && value instanceof String text
                && com.google.common.base.Utf8.encodedLength(text) > codec.limits().valueBytes()) {
            throw new IllegalArgumentException("字段超出字节限额 " + type);
        }
        return encode(type, binding, binding.codec(), value);
    }

    private <J> DataValue encode(DataType type, JavaBinding binding, JavaDataCodec<J> encoder, Object value) {
        J typed = encoder.javaType().cast(value);
        if (encoder instanceof JavaDataCodec.Snapshotting<J> safe) {
            J snapshot = safe.copy(typed);
            if (snapshot == null) throw new IllegalArgumentException("快照不能为空 " + type);
            return new DataValueImpl(type, codec.limits().valueBytes(), null, binding, snapshot, () -> safe.encodeJava(snapshot));
        }
        return raw(type, encoder.encodeJava(typed));
    }

    @Override public <J> J toJava(DataValue value, Class<J> expectedType) {
        codec();
        DataType type = value.type();
        Object decoded;
        if (OBJECT.equals(type)) decoded = object(value);
        else if (LIST.equals(type)) decoded = list(value);
        else {
            JavaBinding binding = java.get(type);
            if (binding == null || !expectedType.isAssignableFrom(binding.javaType)) {
                throw new IllegalArgumentException("没有匹配的 Java 转换 " + type + " -> " + expectedType);
            }
            var decoder = binding.codec();
            decoded = decoder instanceof JavaDataCodec.Snapshotting<?> safe && value instanceof DataValueImpl stored
                    ? stored.read(binding, safe) : decoder.decodeJava(value.bytes());
        }
        if (!expectedType.isInstance(decoded)) throw new IllegalArgumentException("Java 输出类型不匹配 " + type);
        return expectedType.cast(decoded);
    }

    DataValue raw(DataType type, byte[] bytes) {
        if (bytes == null) throw new IllegalArgumentException("转换器返回了 null 字节 " + type);
        return new DataValueImpl(type, codec.limits().valueBytes(), bytes, null, null, null);
    }

    DataValue nullValue() {
        codec();
        return raw(NULL, new byte[0]);
    }

    @SuppressWarnings("unchecked")
    DataValue container(DataType type, byte[] bytes, Object parsed) {
        return new DataValueImpl(type, codec.limits().valueBytes(), bytes, codec, parsed,
                () -> OBJECT.equals(type) ? codec.encode((DataObject) parsed) : codec.encodeList((List<DataValue>) parsed));
    }

    DataObject object(DataValue value) {
        if (!OBJECT.equals(value.type())) throw new IllegalArgumentException("需要子对象，实际为 " + value.type());
        if (value instanceof DataValueImpl v && v.cached(codec) instanceof DataObject object) return object;
        return codec.decode(value.bytes());
    }

    @SuppressWarnings("unchecked")
    List<DataValue> list(DataValue value) {
        if (!LIST.equals(value.type())) throw new IllegalArgumentException("需要列表，实际为 " + value.type());
        if (value instanceof DataValueImpl v && v.cached(codec) instanceof List<?> list) return (List<DataValue>) list;
        return codec.decodeList(value.bytes());
    }

    @Override public Optional<DataValue> fromLua(DataType type, LuaValue value) {
        codec();
        if (NULL.equals(type)) {
            if (!value.isNil()) throw new IllegalArgumentException("需要 Lua nil");
            return Optional.of(nullValue());
        }
        if (structural(type)) return Optional.of(projection.fromTable(type, value));
        var binding = lua.get(type);
        return binding == null ? Optional.empty() : Optional.of(raw(type, binding.get().encodeLua(value)));
    }

    @Override public Optional<LuaValue> toLua(DataValue value) {
        codec();
        DataType type = value.type();
        if (NULL.equals(type)) return Optional.of(Constants.NIL);
        if (OBJECT.equals(type)) return Optional.of(toLuaTable(object(value)));
        if (LIST.equals(type)) return Optional.of(projection.list(list(value)));
        var binding = lua.get(type);
        if (binding == null) return Optional.empty();
        LuaValue decoded = binding.get().decodeLua(value.bytes());
        if (decoded == null) throw new IllegalArgumentException("Lua 转换器不能返回 Java null");
        return Optional.of(decoded);
    }

    @Override public LuaValue toLuaTable(DataObject object) { codec(); return projection.table(object); }
    @Override public LuaValue toLuaView(DataObject object) { codec(); return projection.view(object); }

    /** 仅供运行帧写回私有表。原始字段只在此路径参与合并，不随宿主参数、返回值传出。 */
    public DataValue mergeLuaTable(LuaTable table, Map<LuaTable, DataValue> sources) {
        return projection.merge(table, sources);
    }
}

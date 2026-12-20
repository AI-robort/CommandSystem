package org.blackhuhu.commandsystem.util.data_object.codec;

import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.common.util.Lazy;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.Value;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.data.codec.JavaDataCodec;
import org.blackhuhu.commandsystem.api.data.codec.LuaDataCodec;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import static org.blackhuhu.commandsystem.util.data_object.DataTypes.*;

/** 编解码器注册表。装配阶段单线程写入，freeze 后并发只读。 */
public final class DataCodecRegistry implements org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry {
    public static final Limits DEFAULT_LIMITS = new Limits(16 << 20, 16_384, 1024, 8 << 20, 64, 100_000);
    private final Limits limits;
    private final Object context = new Object();

    public DataCodecRegistry() { this(DEFAULT_LIMITS); }

    public DataCodecRegistry(Limits limits) {
        if (limits == null || limits.objectBytes() <= 0 || limits.fields() <= 0 || limits.keyBytes() <= 0
                || limits.valueBytes() <= 0 || limits.depth() <= 0 || limits.elements() <= 0)
            throw new IllegalArgumentException("所有数据限额必须为正数");
        this.limits = limits;
    }

    @Override public Limits limits() { return limits; }
    public Object context() { return context; }

    private record JavaBinding(Class<?> javaType, Lazy<? extends JavaDataCodec<?>> factory) {
        JavaDataCodec<?> codec() {
            JavaDataCodec<?> codec = factory.get();
            if (codec.javaType() != javaType) throw new IllegalArgumentException("编解码器声明的 Java 类型不匹配 " + javaType);
            return codec;
        }
    }

    private final Map<DataType, Lazy<?>> structures = new HashMap<>();
    private final Map<DataType, Lazy<? extends LuaDataCodec>> lua = new HashMap<>();
    private final Map<DataType, JavaBinding> java = new HashMap<>();
    private final Map<DataType, Class<?>> types = new HashMap<>();
    private final Map<Class<?>, DataType> automatic = new HashMap<>();
    private final Map<Class<?>, DataType> inferred = new HashMap<>();
    private volatile boolean frozen;

    void requireFrozen() {
        if (!frozen) throw new IllegalStateException("请先发布编解码索引");
    }

    public void registerStructure(DataType type, Supplier<?> factory) {
        if (frozen) throw new IllegalStateException("编解码索引已发布");
        if (!OBJECT.equals(type) && !LIST.equals(type)) throw new IllegalArgumentException("未知结构类型 " + type);
        if (structures.containsKey(type)) return;
        if (OBJECT.equals(type)) {
            var actual = org.blackhuhu.commandsystem.util.data_object.DataObject.class;
            var previous = automatic.putIfAbsent(actual, OBJECT);
            if (previous != null && !previous.equals(OBJECT)) throw new IllegalArgumentException("重复的对象自动转换格式");
        }
        structures.put(type, Lazy.of(factory));
    }

    @Override @SuppressWarnings("unchecked")
    public Binary<DataObject> objectCodec() {
        requireFrozen();
        return (Binary<DataObject>) structures.get(OBJECT).get();
    }

    @Override @SuppressWarnings("unchecked")
    public Binary<List<ValueContainer>> listCodec() {
        requireFrozen();
        return (Binary<List<ValueContainer>>) structures.get(LIST).get();
    }

    /** 仅校验注册声明，不能在写入时触发惰性工厂。 */
    public Class<?> javaType(DataType type) {
        requireFrozen();
        var binding = java.get(type);
        if (binding == null) throw new IllegalArgumentException("未登记的 Java 数据类型 " + type);
        return binding.javaType();
    }

    @Override public JavaDataCodec<?> javaCodec(DataType type) {
        requireFrozen();
        var binding = java.get(type);
        if (binding == null) throw new IllegalArgumentException("缺少 Java 编解码器 " + type);
        return binding.codec();
    }

    @Override public LuaDataCodec luaCodec(DataType type) {
        requireFrozen();
        var binding = lua.get(type);
        if (binding == null) throw new IllegalArgumentException("缺少 Lua 编解码器 " + type);
        return binding.get();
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
        if (Value.class.isAssignableFrom(javaType) || ValueContainer.class.isAssignableFrom(javaType)) throw new IllegalArgumentException("不能为字段包装类登记转换器");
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
        Class<?> key = types.get(type);
        var previous = automatic.putIfAbsent(key, type);
        if (previous != null && !previous.equals(type)) throw new IllegalArgumentException("多个自动写出格式 " + key);
    }

    /** 原始引用必须显式登记，不使用数字扩宽或容器推断。 */
    @Override public DataType automaticType(Object reference) {
        requireFrozen();
        return automatic.get(reference.getClass());
    }

    @Override public void freeze() {
        if (frozen) throw new IllegalStateException("编解码索引已发布");
        if (!structures.containsKey(OBJECT) || !structures.containsKey(LIST))
            DataObjectTypeRegister.builtins().installStructures(this);
        if (!structures.containsKey(OBJECT) || !structures.containsKey(LIST))
            throw new IllegalStateException("缺少内置对象或列表声明");
        Map<Class<?>, DataType> unique = new HashMap<>();
        Set<Class<?>> ambiguous = new HashSet<>();
        for (var entry : types.entrySet()) {
            Class<?> key = entry.getValue();
            if (unique.putIfAbsent(key, entry.getKey()) != null) ambiguous.add(key);
        }
        for (var key : ambiguous) unique.put(key, null);
        inferred.putAll(unique);
        inferred.putAll(automatic);
        frozen = true;
    }

    @Override public boolean hasJava(DataType type) {
        requireFrozen();
        return structural(type) || java.containsKey(type);
    }

    @Override public boolean hasLua(DataType type) {
        requireFrozen();
        return structural(type) || lua.containsKey(type);
    }

    @Override public Optional<DataType> inferJavaType(Object value) {
        requireFrozen();
        if (value == null) return Optional.empty();
        if (value instanceof ValueContainer field) value = field.current();
        if (value instanceof Value field) return Optional.ofNullable(field.type());
        Class<?> key = value.getClass();
        if (!inferred.containsKey(key)) {
            if (value instanceof Map || value instanceof DataObject) return Optional.of(OBJECT);
            if (value instanceof List) return Optional.of(LIST);
            if (value instanceof Byte || value instanceof Short || value instanceof Integer) key = Long.class;
            if (value instanceof Float) key = Double.class;
        }
        return Optional.ofNullable(inferred.get(key));
    }
}

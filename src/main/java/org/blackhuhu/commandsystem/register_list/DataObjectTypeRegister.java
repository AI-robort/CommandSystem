package org.blackhuhu.commandsystem.register_list;

import com.google.common.reflect.TypeToken;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.neoforge.common.util.Lazy;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.AutoRegistry;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.data.codec.JavaDataCodec;
import org.blackhuhu.commandsystem.api.data.codec.LuaDataCodec;
import org.blackhuhu.commandsystem.api.data.codec.RegisterDataCodec;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.auto_register.data_object_type_register.BuiltinCodecs;
import org.blackhuhu.commandsystem.util.data_object.DataCodecRegistryImpl;
import org.blackhuhu.commandsystem.util.data_object.DataObjectCodecImpl;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;
import org.blackhuhu.commandsystem.util.infrastructure.RegistrationFactory;
import org.blackhuhu.commandsystem.version.VersionManager;
import org.blackhuhu.commandsystem.version.VersionManager.Entry;

import java.lang.reflect.TypeVariable;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/** 共享扫描到的构造声明。逻辑端装配时才创建各自的 Lazy，首次转换才执行构造器。 */
public final class DataObjectTypeRegister implements AutoRegistry.VersionedRegistryHandler {
    private record Declaration(Class<?> javaType, boolean isDefault, Supplier<?> factory) {}

    private final Map<DataType, Entry<Declaration>> javaEntries = new LinkedHashMap<>();
    private final VersionManager<DataType, Declaration> javaVersions = new VersionManager<>("data/java", javaEntries);

    private final Map<DataType, Entry<Declaration>> luaEntries = new LinkedHashMap<>();
    private final VersionManager<DataType, Declaration> luaVersions = new VersionManager<>("data/lua", luaEntries);

    @Override
    public void register(ModFileScanData.AnnotationData data, Dist dist, String modId, String version)
            throws ClassNotFoundException {
        Class<?> type = Class.forName(data.clazz().getClassName(), false, Thread.currentThread().getContextClassLoader());
        register(type, modId, version);
    }

    private void register(Class<?> type, String provider, String version) {
        RegisterDataCodec spec = type.getDeclaredAnnotation(RegisterDataCodec.class);
        if (spec == null) throw new IllegalArgumentException("缺少编解码注册声明 " + type.getName());
        DataType key = new DataType(spec.id(), spec.version());
        DataCodecRegistryImpl.checkType(key);
        if (DataTypes.structural(key)) throw new IllegalArgumentException("不能覆盖协议结构 " + key);

        boolean binary = JavaDataCodec.class.isAssignableFrom(type);
        boolean lua = LuaDataCodec.class.isAssignableFrom(type);
        if (!binary && !lua) throw new IllegalArgumentException("编解码接口与声明不符 " + type.getName());
        Class<?> javaType = valueType(type, binary ? JavaDataCodec.class : LuaDataCodec.class);
        if (binary && lua && valueType(type, LuaDataCodec.class) != javaType)
            throw new IllegalArgumentException("同一转换器的 Java 类型不一致 " + key);
        for (var entries : java.util.List.of(javaEntries, luaEntries)) {
            var current = entries.get(key);
            if (current != null && current.declaration().javaType() != javaType)
                throw new IllegalArgumentException("同一数据类型的 Java 契约不一致 " + key);
        }
        var declaration = new Declaration(javaType, spec.defaultForJava(), RegistrationFactory.factory(type));
        var entry = new Entry<>(version, provider, type.getName(), declaration);
        if (binary) javaVersions.register(key, entry);
        if (lua) luaVersions.register(key, entry);
    }

    private static Class<?> valueType(Class<?> type, Class<?> contract) {
        var resolved = TypeToken.of(type).resolveType(contract.getTypeParameters()[0]);
        if (resolved.getType() instanceof TypeVariable<?>) {
            throw new IllegalArgumentException("无法推断转换器的泛型参数 " + type.getName());
        }
        return resolved.getRawType();
    }

    /** 独立 JVM 或工具使用。游戏内由 AutoRegistry 统一扫描，包括其他模组的实现。 */
    public static DataObjectTypeRegister builtins() {
        var register = new DataObjectTypeRegister();
        for (Class<?> type : BuiltinCodecs.class.getDeclaredClasses()) {
            if (type.isAnnotationPresent(RegisterDataCodec.class)) {
                register.register(type, Commandsystem.MODID, type.getDeclaredAnnotation(Version.class).value());
            }
        }
        return register;
    }

    public DataObjectCodecImpl create() {
        return create(DataCodecRegistryImpl.DEFAULT_LIMITS);
    }

    /** 每次构建一份独立索引。 */
    public DataObjectCodecImpl create(DataObjectCodec.Limits limits) {
        var registry = new DataCodecRegistryImpl();
        var codec = new DataObjectCodecImpl(registry, limits);
        javaEntries.forEach((key, entry) -> {
            var definition = entry.declaration();
            registry.registerLazyJava(key, definition.javaType(), Lazy.of(() -> (JavaDataCodec<?>) definition.factory().get()));
            if (definition.isDefault()) registry.setJavaDefault(key);
        });
        luaEntries.forEach((key, entry) -> {
            var definition = entry.declaration();
            registry.registerLazyLua(key, definition.javaType(), Lazy.of(() -> (LuaDataCodec<?>) definition.factory().get()));
            if (definition.isDefault()) registry.setJavaDefault(key);
        });
        registry.freeze();
        return codec;
    }
}

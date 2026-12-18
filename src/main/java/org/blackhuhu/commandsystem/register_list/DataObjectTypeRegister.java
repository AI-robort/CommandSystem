package org.blackhuhu.commandsystem.register_list;

import com.google.common.reflect.TypeToken;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.neoforge.common.util.Lazy;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.AutoRegistry;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.codec.JavaDataCodec;
import org.blackhuhu.commandsystem.api.data.codec.LuaDataCodec;
import org.blackhuhu.commandsystem.api.data.codec.RegisterDataCodec;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.auto_register.data_object_type_register.BuiltinCodecs;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;
import org.blackhuhu.commandsystem.util.data_object.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.util.data_object.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.util.infrastructure.RegistrationFactory;
import org.blackhuhu.commandsystem.version.VersionManager.Entry;
import org.blackhuhu.commandsystem.version.VersionManager;

import java.lang.reflect.TypeVariable;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/** 共享扫描到的构造声明。逻辑端装配时才创建各自的 Lazy，首次转换才执行构造器。 */
public final class DataObjectTypeRegister implements AutoRegistry.VersionedRegistryHandler {
    private static final DataObjectTypeRegister SCANNED = new DataObjectTypeRegister();

    static void onScan(ModFileScanData.AnnotationData data, Dist dist, String modId, String version)
            throws ClassNotFoundException {
        SCANNED.register(data, dist, modId, version);
    }

    /** 各逻辑端按扫描结果创建各自的编解码器。 */
    public static DataObjectCodec createDataObjects() {
        if (!AutoRegistry.isReady()) throw new IllegalStateException("自动注册尚未完成");
        return SCANNED.create();
    }

    private record Declaration(Class<?> javaType, boolean isDefault, Supplier<?> factory) {}

    private final Map<DataType, Entry<Supplier<?>>> luaEntries = new LinkedHashMap<>();
    private final VersionManager<DataType, Supplier<?>> luaVersions = new VersionManager<>("data/lua", luaEntries);
    private final Map<DataType, Entry<Declaration>> javaEntries = new LinkedHashMap<>();
    private final VersionManager<DataType, Declaration> javaVersions = new VersionManager<>("data/java", javaEntries);

    @Override
    public void register(ModFileScanData.AnnotationData data, Dist dist, String modId, String version)
            throws ClassNotFoundException {
        String member = data.clazz().getClassName();
        Class<?> type = Class.forName(member, false, Thread.currentThread().getContextClassLoader());
        register(type, modId, version);
    }

    private void register(Class<?> type, String provider, String version) {
        RegisterDataCodec spec = type.getDeclaredAnnotation(RegisterDataCodec.class);
        if (spec == null) throw new IllegalArgumentException("缺少编解码注册声明 " + type.getName());
        DataType key = new DataType(spec.id(), spec.version());
        DataCodecRegistry.checkType(key);
        if (DataTypes.structural(key)) throw new IllegalArgumentException("不能覆盖协议结构 " + key);

        boolean java = JavaDataCodec.class.isAssignableFrom(type);
        boolean lua = LuaDataCodec.class.isAssignableFrom(type);
        if (!java && (!lua || spec.defaultForJava()))
            throw new IllegalArgumentException("编解码接口与声明不符 " + type.getName());
        var factory = RegistrationFactory.factory(type);
        if (java) {
            Class<?> javaType = valueType(type, JavaDataCodec.class);
            var current = javaEntries.get(key);
            if (current != null && current.declaration().javaType() != javaType)
                throw new IllegalArgumentException("同一数据类型的 Java 契约不一致 " + key);
            var declaration = new Declaration(javaType, spec.defaultForJava(), factory);
            javaVersions.register(key, new Entry<>(version, provider, type.getName(), declaration));
        }
        if (lua) luaVersions.register(key, new Entry<>(version, provider, type.getName(), factory));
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
                var declared = type.getDeclaredAnnotation(Version.class);
                String version = declared == null ? "" : declared.value().strip();
                if (VersionManager.hasVersion(version, Commandsystem.MODID, type.getName()))
                    register.register(type, Commandsystem.MODID, version);
            }
        }
        return register;
    }

    public DataObjectCodec create() {
        return create(DataCodecRegistry.DEFAULT_LIMITS);
    }

    /** 每次构建一份独立索引。 */
    public DataObjectCodec create(DataObjectCodec.Limits limits) {
        var registry = new DataCodecRegistry();
        var codec = new DataObjectCodec(registry, limits);
        javaEntries.forEach((key, entry) -> {
            var definition = entry.declaration();
            registry.registerLazyJava(key, definition.javaType(), Lazy.of(() -> (JavaDataCodec<?>) definition.factory().get()));
            if (definition.isDefault()) registry.setJavaDefault(key);
        });
        luaEntries.forEach((key, entry) ->
                registry.registerLazyLua(key, Lazy.of(() -> (LuaDataCodec) entry.declaration().get())));
        registry.freeze();
        return codec;
    }
}

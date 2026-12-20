package org.blackhuhu.commandsystem.register_list;

import com.google.common.reflect.TypeToken;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.neoforge.common.util.Lazy;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.AutoRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.data.codec.JavaDataCodec;
import org.blackhuhu.commandsystem.api.data.codec.LuaDataCodec;
import org.blackhuhu.commandsystem.api.data.codec.RegisterDataCodec;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;
import org.blackhuhu.commandsystem.util.data_object.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.util.infrastructure.RegistrationFactory;
import org.blackhuhu.commandsystem.version.VersionManager.Entry;
import org.blackhuhu.commandsystem.version.VersionManager;

import java.lang.reflect.TypeVariable;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** 统一登记协议类型。只在首次使用某种转换时创建胜出的转换器。 */
public final class DataObjectTypeRegister implements AutoRegistry.VersionedRegistryHandler {
    private static final DataObjectTypeRegister SCANNED = new DataObjectTypeRegister();

    private static final Lazy<DataCodecRegistry> SHARED = Lazy.of(SCANNED::create);

    static void onScan(ModFileScanData.AnnotationData data, Dist dist, String modId, String version)
            throws ClassNotFoundException {
        SCANNED.register(data, dist, modId, version);
    }

    /** 游戏内的客户端和集成服务端共用同一份已发布的编解码注册表。 */
    public static DataCodecRegistry createDataObjects() {
        if (!AutoRegistry.isReady()) throw new IllegalStateException("自动注册尚未完成");
        return SHARED.get();
    }

    /** 业务取值使用游戏内共享注册表。未运行模组扫描的独立工具只装配内置声明。 */
    public static DataCodecRegistry shared() {
        return AutoRegistry.isReady() ? createDataObjects() : Standalone.CODEC;
    }

    private static final class Standalone {
        static final DataCodecRegistry CODEC = builtins().create();
    }

    private record Declaration(Class<?> javaType, boolean automatic, Supplier<?> factory) {}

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
        if (DataTypes.structural(key)) {
            boolean object = key.equals(DataTypes.OBJECT) && spec.javaType() == DataObject.class
                    && new TypeToken<DataCodecRegistry.Binary<DataObject>>() {}.isSupertypeOf(type);
            boolean list = key.equals(DataTypes.LIST) && spec.javaType() == List.class
                    && new TypeToken<DataCodecRegistry.Binary<List<ValueContainer>>>() {}.isSupertypeOf(type);
            if ((!object && !list) || JavaDataCodec.class.isAssignableFrom(type) || LuaDataCodec.class.isAssignableFrom(type))
                throw new IllegalArgumentException("结构编解码器与声明不符 " + key);
            var declaration = new Declaration(spec.javaType(), false, RegistrationFactory.factory(type));
            javaVersions.register(key, new Entry<>(version, provider, type.getName(), declaration));
            return;
        }

        boolean java = JavaDataCodec.class.isAssignableFrom(type);
        boolean lua = LuaDataCodec.class.isAssignableFrom(type);
        boolean automatic = spec.javaType() != void.class;
        if (!java && (!lua || automatic))
            throw new IllegalArgumentException("编解码接口与声明不符 " + type.getName());
        var factory = RegistrationFactory.factory(type);
        if (java) {
            Class<?> javaType = valueType(type, JavaDataCodec.class);
            if (automatic && spec.javaType() != javaType)
                throw new IllegalArgumentException("自动转换类与 Java 编解码器不一致 " + key);
            var current = javaEntries.get(key);
            if (current != null && current.declaration().javaType() != javaType)
                throw new IllegalArgumentException("同一数据类型的 Java 契约不一致 " + key);
            var declaration = new Declaration(javaType, automatic, factory);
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

    /** 手工组装的标量表也使用同一组内置结构声明。已选版的实现优先。 */
    public void installStructures(DataCodecRegistry registry) {
        javaEntries.forEach((key, entry) -> {
            if (DataTypes.structural(key)) registry.registerStructure(key, entry.declaration().factory());
        });
    }

    public DataCodecRegistry create() {
        return create(DataCodecRegistry.DEFAULT_LIMITS);
    }

    /** 独立工具和测试可按指定限额装配，不改变游戏的共享索引。 */
    public DataCodecRegistry create(DataCodecRegistry.Limits limits) {
        var registry = new DataCodecRegistry(limits);
        installStructures(registry);
        javaEntries.forEach((key, entry) -> {
            if (DataTypes.structural(key)) return;
            var definition = entry.declaration();
            registry.registerLazyJava(key, definition.javaType(), Lazy.of(() -> (JavaDataCodec<?>) definition.factory().get()));
            if (definition.automatic()) registry.setJavaDefault(key);
        });
        luaEntries.forEach((key, entry) ->
                registry.registerLazyLua(key, Lazy.of(() -> (LuaDataCodec) entry.declaration().get())));
        registry.freeze();
        return registry;
    }
}

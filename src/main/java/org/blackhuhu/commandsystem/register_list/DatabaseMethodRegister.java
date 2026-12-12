package org.blackhuhu.commandsystem.register_list;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.modscan.ModAnnotation;
import net.neoforged.neoforge.common.util.Lazy;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.AutoRegistry;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.version.VersionManager;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;

import static org.objectweb.asm.Opcodes.ACC_ABSTRACT;
import static org.objectweb.asm.Opcodes.ACC_BRIDGE;
import static org.objectweb.asm.Opcodes.ACC_STATIC;
import static org.objectweb.asm.Opcodes.ACC_SYNTHETIC;

/** 按端选择版本，只检查胜出类的字节码。存储类型和读取函数在首次使用时解析。 */
public final class DatabaseMethodRegister implements AutoRegistry.VersionedRegistryHandler {
    private static final String GETTER = Type.getDescriptor(DataGetter.class);
    private static final String BAKE = Type.getDescriptor(Bake.class);
    private static final MethodType BAKE_TYPE = MethodType.methodType(CompletionStage.class, Cache.class);

    private static final class Declarations {
        final Map<String, VersionManager.Entry<Side>> entries = new LinkedHashMap<>();
        final VersionManager<String, Side> versions;

        Declarations(String path) {
            versions = new VersionManager<>(path, entries);
        }
    }

    private final Declarations client = new Declarations("client/database");
    private final Declarations server = new Declarations("server/database");

    @Override
    public void register(ModFileScanData.AnnotationData data, Dist dist, String modId, String version) {
        String key = (String) data.annotationData().get("key");
        Side side = Side.valueOf(((ModAnnotation.EnumHolder) data.annotationData().get("side")).value());
        var entry = new VersionManager.Entry<>(version, modId, data.clazz().getClassName(), side);
        if (side != Side.SERVER && dist == Dist.CLIENT) client.versions.register(key, entry);
        if (side != Side.CLIENT) server.versions.register(key, entry);
    }

    public void install(Side side, DatabaseRegistryImpl registry) {
        Objects.requireNonNull(registry);
        if (Objects.requireNonNull(side) == Side.COMMON) throw new IllegalArgumentException("需要具体的运行端");
        var local = side == Side.CLIENT ? client : server;
        local.entries.forEach((key, entry) -> install(registry, key, entry, side));
        if (side == Side.CLIENT) {
            server.entries.forEach((key, entry) -> install(registry, key, entry, Side.COMMON));
        }
    }

    /** COMMON 分支仅提取请求桩，不向客户端登记服务端类型提供方或方法句柄。 */
    private static void install(DatabaseRegistryImpl registry, String moduleKey,
                                VersionManager.Entry<Side> entry, Side target) {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        String path = entry.member().replace('.', '/') + ".class";
        try (var stream = loader.getResourceAsStream(path)) {
            if (moduleKey.indexOf(':') >= 0) throw new IllegalArgumentException("存储键不能含冒号");
            if (stream == null) throw new IOException("找不到存储类 " + path);
            var node = new ClassNode();
            new ClassReader(stream).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            var getters = declarations(node, moduleKey, entry.declaration());
            if (target == Side.COMMON) {
                for (Getter getter : getters.values()) {
                    if (getter.side == Side.COMMON) registry.registerProxy(getter.key, getter.watch);
                }
                return;
            }
            Lazy<Class<? extends Module>> type = Lazy.of(() -> resolve(entry.member(), loader));
            registry.registerDatabaseMethod(moduleKey, type::get);
            for (Getter getter : getters.values()) {
                if (getter.side == target || target == Side.SERVER && getter.side == Side.COMMON) {
                    getter.bind(registry, type);
                    if (getter.side == Side.COMMON) registry.exposeCommon(getter.key);
                }
            }
        } catch (IOException | RuntimeException failure) {
            throw new IllegalArgumentException("装配数据库模块失败 " + moduleKey + " / " + entry.member(), failure);
        }
    }

    private static Class<? extends Module> resolve(String name, ClassLoader loader) {
        try {
            return Class.forName(name, false, loader).asSubclass(Module.class);
        } catch (ClassNotFoundException | ClassCastException failure) {
            throw new IllegalStateException("无法解析数据库存储类型 " + name, failure);
        }
    }

    /** 先完成整类校验，再登记存储和入口，避免无效方法留下半套声明。 */
    private static Map<String, Getter> declarations(ClassNode node, String moduleKey, Side storageSide) {
        if ((node.access & ACC_ABSTRACT) != 0 || node.methods.stream()
                .noneMatch(method -> method.name.equals("<init>") && method.desc.equals("()V"))) {
            throw new IllegalArgumentException("存储须为具有无参构造器的具体类");
        }
        Map<String, Getter> getters = new LinkedHashMap<>();
        for (MethodNode method : node.methods) {
            if (method.visibleAnnotations == null || (method.access & (ACC_SYNTHETIC | ACC_BRIDGE)) != 0) continue;
            AnnotationNode declaration = null;
            boolean bake = false;
            for (var annotation : method.visibleAnnotations) {
                if (GETTER.equals(annotation.desc)) declaration = annotation;
                if (BAKE.equals(annotation.desc)) bake = true;
            }
            if (bake && (declaration != null || !matches(method, BAKE_TYPE, Void.class))) {
                throw new IllegalArgumentException("无效的烘焙声明 " + method.name + method.desc);
            }
            if (declaration == null) continue;
            Getter getter = Getter.parse(moduleKey, method, declaration);
            if (!getter.allowedOn(storageSide)) {
                throw new IllegalArgumentException("读取方法与存储类归属端不兼容 " + method.name);
            }
            if (getters.putIfAbsent(getter.key, getter) != null) {
                throw new IllegalArgumentException("读取键重复 " + getter.key);
            }
        }
        return getters;
    }

    /** 仅比对擦除后的描述符无法拒绝原始 CompletionStage 或错误的泛型实参。 */
    private static boolean matches(MethodNode method, MethodType type, Class<?> result) {
        String descriptor = type.descriptorString();
        if ((method.access & (ACC_STATIC | ACC_ABSTRACT)) != 0 || !descriptor.equals(method.desc)) return false;
        if (type.returnType() != CompletionStage.class) {
            return method.signature == null || descriptor.equals(method.signature);
        }
        String signature = descriptor.substring(0, descriptor.length() - 1) + "<" + result.descriptorString() + ">;";
        return signature.equals(method.signature);
    }

    private record Getter(String key, String name, Side side, boolean watch, MethodType type) {
        static Getter parse(String moduleKey, MethodNode method, AnnotationNode annotation) {
            String key = null;
            Side side = null;
            for (int i = 0; i < annotation.values.size(); i += 2) {
                Object value = annotation.values.get(i + 1);
                switch ((String) annotation.values.get(i)) {
                    case "key" -> key = (String) value;
                    case "side" -> side = Side.valueOf(((String[]) value)[1]);
                }
            }
            boolean watch = Type.getArgumentCount(method.desc) == 2;
            boolean async = Type.getReturnType(method.desc).equals(Type.getType(CompletionStage.class));
            var type = MethodType.methodType(async ? CompletionStage.class : DataObject.class, DataObject.class);
            if (watch) type = type.appendParameterTypes(DirtyMarkTransfer.class);
            if (key == null || key.isBlank() || side == null || !matches(method, type, DataObject.class)) {
                throw new IllegalArgumentException("无效的数据获取声明 " + method.name + method.desc);
            }
            return new Getter(moduleKey + ":" + key, method.name, side, watch, type);
        }

        boolean allowedOn(Side storageSide) {
            return switch (storageSide) {
                case CLIENT -> side == Side.CLIENT;
                case SERVER -> side != Side.CLIENT;
                case COMMON -> true;
            };
        }

        void bind(DatabaseRegistryImpl registry, Lazy<Class<? extends Module>> owner) {
            Lazy<MethodHandle> method = Lazy.of(() -> {
                var storage = owner.get();
                try {
                    return MethodHandles.privateLookupIn(storage, MethodHandles.lookup()).findVirtual(storage, name, type);
                } catch (ReflectiveOperationException failure) {
                    throw new IllegalStateException("无法解析数据库读取方法 " + key + " / " + name, failure);
                }
            });
            if (type.returnType() == CompletionStage.class) {
                if (watch) registry.registerAsyncDataGetter(key, (s, a, d) -> call(method.get(), s, a, d));
                else registry.registerAsyncDataGetter(key, (s, a) -> call(method.get(), s, a, null));
            } else {
                if (watch) registry.registerDataGetter(key, (s, a, d) -> call(method.get(), s, a, d));
                else registry.registerDataGetter(key, (s, a) -> call(method.get(), s, a, null));
            }
        }

        /** 只捕获未绑定的方法句柄。接收实例由注册表在每次读取时选择。 */
        @SuppressWarnings("unchecked")
        private <R> R call(MethodHandle method, Module storage, DataObject args, DirtyMarkTransfer dirty) {
            try {
                return (R) (watch ? method.invoke(storage, args, dirty) : method.invoke(storage, args));
            } catch (RuntimeException | Error failure) {
                throw failure;
            } catch (Throwable failure) {
                throw new CompletionException(failure);
            }
        }
    }
}

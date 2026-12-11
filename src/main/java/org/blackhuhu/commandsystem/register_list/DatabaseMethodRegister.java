package org.blackhuhu.commandsystem.register_list;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.modscan.ModAnnotation;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.AutoRegistry;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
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

/** 先按端选择存储类的版本，再从胜出类导出读取函数。客户端从服务端声明提取 COMMON 桩。 */
public final class DatabaseMethodRegister implements AutoRegistry.VersionedRegistryHandler {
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

    /** COMMON 分支仅读取字节码，不在客户端加载服务端实现或其依赖。 */
    private static void install(DatabaseRegistryImpl registry, String moduleKey,
                                VersionManager.Entry<Side> entry, Side target) {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        String path = entry.member().replace('.', '/') + ".class";
        try (var stream = loader.getResourceAsStream(path)) {
            if (stream == null) throw new IOException("找不到存储类 " + path);
            var node = new ClassNode();
            new ClassReader(stream).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            MethodHandles.Lookup lookup = null;
            if (target != Side.COMMON) {
                var type = Class.forName(entry.member(), false, loader).asSubclass(Module.class);
                registry.registerDatabaseMethod(moduleKey, new ModuleHandle<>(type));
                lookup = MethodHandles.privateLookupIn(type, MethodHandles.lookup());
            }
            for (MethodNode method : node.methods) {
                if (method.visibleAnnotations == null || (method.access & (ACC_SYNTHETIC | ACC_BRIDGE)) != 0) continue;
                for (var annotation : method.visibleAnnotations) {
                    if (!annotation.desc.equals(Type.getDescriptor(DataGetter.class))) continue;
                    var getter = Getter.parse(method, annotation);
                    if (!getter.allowedOn(entry.declaration())) {
                        throw new IllegalArgumentException("读取方法与存储类归属端不兼容 " + method.name);
                    }
                    if (target == Side.COMMON) {
                        if (getter.side == Side.COMMON) registry.registerProxy(getter.key, getter.watch);
                    } else if (getter.side == target || target == Side.SERVER && getter.side == Side.COMMON) {
                        getter.bind(registry, moduleKey, lookup.findVirtual(lookup.lookupClass(), method.name, getter.type));
                        if (getter.side == Side.COMMON) registry.exposeCommon(getter.key);
                    }
                }
            }
        } catch (IOException | ReflectiveOperationException | RuntimeException failure) {
            throw new IllegalArgumentException("装配数据库模块失败 " + moduleKey + " / " + entry.member(), failure);
        }
    }

    private record Getter(String key, Side side, boolean watch, MethodType type) {
        static Getter parse(MethodNode method, AnnotationNode annotation) {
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
            // 擦除后的 CompletionStage 无法区分原始类型和错误的泛型实参。
            String descriptor = type.descriptorString();
            String signature = async ? descriptor.substring(0, descriptor.length() - 1)
                    + "<" + DataObject.class.descriptorString() + ">;" : descriptor;
            if (key == null || key.isBlank() || side == null || (method.access & (ACC_STATIC | ACC_ABSTRACT)) != 0
                    || !descriptor.equals(method.desc)
                    || (async || method.signature != null) && !signature.equals(method.signature)) {
                throw new IllegalArgumentException("无效的数据获取声明 " + method.name + method.desc);
            }
            return new Getter(key, side, watch, type);
        }

        boolean allowedOn(Side storageSide) {
            return switch (storageSide) {
                case CLIENT -> side == Side.CLIENT;
                case SERVER -> side != Side.CLIENT;
                case COMMON -> true;
            };
        }

        void bind(DatabaseRegistryImpl registry, String moduleKey, MethodHandle method) {
            if (type.returnType() == CompletionStage.class) {
                if (watch) registry.registerAsyncDataGetter(key, moduleKey, (s, a, d) -> call(method, s, a, d));
                else registry.registerAsyncDataGetter(key, moduleKey, (s, a) -> call(method, s, a, null));
            } else {
                if (watch) registry.registerDataGetter(key, moduleKey, (s, a, d) -> call(method, s, a, d));
                else registry.registerDataGetter(key, moduleKey, (s, a) -> call(method, s, a, null));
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

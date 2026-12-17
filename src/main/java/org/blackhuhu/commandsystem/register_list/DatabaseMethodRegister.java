package org.blackhuhu.commandsystem.register_list;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.modscan.ModAnnotation;
import net.neoforged.neoforge.common.util.Lazy;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.AutoRegistry;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.command.CommandFrame;
import org.blackhuhu.commandsystem.api.database.bridge.DataHandle;
import org.blackhuhu.commandsystem.api.database.bridge.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.database.path.PathTree;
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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;

import static org.objectweb.asm.Opcodes.ACC_ABSTRACT;
import static org.objectweb.asm.Opcodes.ACC_BRIDGE;
import static org.objectweb.asm.Opcodes.ACC_STATIC;
import static org.objectweb.asm.Opcodes.ACC_SYNTHETIC;

/** 按端选择版本，只检查胜出类的字节码。存储类型和读取函数在首次使用时解析。 */
public final class DatabaseMethodRegister implements AutoRegistry.VersionedRegistryHandler {
    private static final String HANDLE = Type.getDescriptor(RegisterDataHandle.class);
    private static final MethodType HANDLE_TYPE = MethodType.methodType(DataHandle.class, CommandFrame.class, DataObject.class);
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
        var values = data.annotationData();
        String key = (String) values.get("key");
        Side side = Side.valueOf(((ModAnnotation.EnumHolder) values.get("side")).value());
        var entry = new VersionManager.Entry<>(version, modId, data.clazz().getClassName(), side);
        if (side != Side.SERVER && dist == Dist.CLIENT) client.versions.register(key, entry);
        if (side != Side.CLIENT) server.versions.register(key, entry);
    }

    public void install(Side side, DatabaseRegistryImpl registry) {
        Objects.requireNonNull(registry);
        if (Objects.requireNonNull(side) == Side.COMMON) throw new IllegalArgumentException("需要具体的运行端");
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        var selected = new LinkedHashMap<String, Plan>();
        var declarations = side == Side.CLIENT ? client : server;
        declarations.entries.forEach((key, entry) -> selected.put(key, scan(loader, key, entry, side)));
        selected.forEach((key, plan) -> plan.publish(registry, loader, key));
        // 先保留本地方法，再整批校验远端请求桩。冲突时不能发布部分代理。
        var proxies = new ArrayList<Getter>();
        if (side == Side.CLIENT) {
            server.entries.forEach((key, entry) -> {
                var remote = scan(loader, key, entry, Side.SERVER);
                var local = selected.get(key);
                remote.getters.forEach((shape, getter) -> {
                    if (getter.side != Side.COMMON) return;
                    if (local != null && local.getters.containsKey(shape)) {
                        throw new IllegalArgumentException("读取路径冲突 " + local.getters.get(shape).key + " / " + getter.key);
                    }
                    proxies.add(getter);
                });
            });
        }
        proxies.forEach(getter -> registry.registerProxy(getter.key, getter.watch));
    }

    private Plan scan(ClassLoader loader, String root, VersionManager.Entry<Side> entry, Side target) {
        String path = entry.member().replace('.', '/') + ".class";
        try (var stream = loader.getResourceAsStream(path)) {
            if (root.isBlank() || root.indexOf(':') >= 0) throw new IllegalArgumentException("存储键无效 " + root);
            if (stream == null) throw new IOException("找不到存储类 " + path);
            var node = new ClassNode();
            new ClassReader(stream).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            var getters = declarations(node, root, entry.declaration(), target == Side.SERVER);
            var handles = handleMethods(node);
            if (!handles.isEmpty() && !implementsType(loader, Type.getInternalName(Module.class),
                    node.interfaces, node.superName, new HashSet<>())) {
                throw new IllegalArgumentException("句柄签发方法需要数据库存储 " + root);
            }
            return new Plan(entry.member(), getters, handles);
        } catch (IOException | RuntimeException failure) {
            throw new IllegalArgumentException("装配数据库模块失败 " + root + " / " + entry.member(), failure);
        }
    }

    private static Map<String, String> handleMethods(ClassNode node) {
        Map<String, String> methods = new LinkedHashMap<>();
        for (var method : node.methods) {
            if (method.visibleAnnotations == null || (method.access & (ACC_SYNTHETIC | ACC_BRIDGE)) != 0) continue;
            for (var annotation : method.visibleAnnotations) {
                if (!HANDLE.equals(annotation.desc)) continue;
                if (!matches(method, HANDLE_TYPE, DataHandle.class) || annotation.values == null
                        || annotation.values.size() != 2 || !"key".equals(annotation.values.getFirst())
                        || !(annotation.values.getLast() instanceof String key) || key.isBlank() || key.contains(":")
                        || methods.putIfAbsent(key, method.name) != null) {
                    throw new IllegalArgumentException("句柄键重复或签发方法无效 " + node.name + "." + method.name);
                }
            }
        }
        return methods;
    }

    private static void bindHandle(DatabaseRegistryImpl registry, Lazy<Class<? extends Module>> owner,
                                   String key, String name) {
        var method = Lazy.of(() -> {
            var type = owner.get();
            try {
                return MethodHandles.privateLookupIn(type, MethodHandles.lookup()).findVirtual(type, name, HANDLE_TYPE);
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("无法解析句柄签发方法 " + key, failure);
            }
        });
        registry.registerDataHandle(key, (storage, frame, request) -> {
            try {
                return (DataHandle) method.get().invoke(storage, frame, request);
            } catch (RuntimeException | Error failure) {
                throw failure;
            } catch (Throwable failure) {
                throw new CompletionException(failure);
            }
        });
    }

    private record Plan(String member, Map<List<String>, Getter> getters, Map<String, String> handles) {
        void publish(DatabaseRegistryImpl registry, ClassLoader loader, String root) {
            Lazy<Class<? extends Module>> type = Lazy.of(() -> resolve(member, loader));
            registry.registerDatabaseMethod(root, type::get);
            handles.forEach((key, name) -> bindHandle(registry, type, root + ":" + key, name));
            for (Getter getter : getters.values()) {
                getter.bind(registry, type);
                if (getter.side == Side.COMMON) registry.exposeCommon(getter.key);
            }
        }
    }

    /** 只读类型层次的类头，支持间接实现，不解析或初始化实现类。 */
    private static boolean implementsType(ClassLoader loader, String required, Iterable<String> interfaces,
                                          String parent, Set<String> seen) throws IOException {
        for (String type : interfaces) {
            if (implementsType(loader, required, type, seen)) return true;
        }
        return implementsType(loader, required, parent, seen);
    }

    private static boolean implementsType(ClassLoader loader, String required, String type, Set<String> seen)
            throws IOException {
        if (type == null || type.startsWith("java/") || !seen.add(type)) return false;
        if (type.equals(required)) return true;
        try (var stream = loader.getResourceAsStream(type + ".class")) {
            if (stream == null) return false;
            var header = new ClassReader(stream);
            return implementsType(loader, required, List.of(header.getInterfaces()), header.getSuperName(), seen);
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
    private Map<List<String>, Getter> declarations(ClassNode node, String moduleKey, Side storageSide,
                                                   boolean serverTable) {
        if ((node.access & ACC_ABSTRACT) != 0 || node.methods.stream()
                .noneMatch(method -> method.name.equals("<init>") && method.desc.equals("()V"))) {
            throw new IllegalArgumentException("存储须为具有无参构造器的具体类");
        }
        Map<List<String>, Getter> getters = new LinkedHashMap<>();
        for (MethodNode method : node.methods) {
            if (method.visibleAnnotations == null || (method.access & (ACC_SYNTHETIC | ACC_BRIDGE)) != 0) continue;
            AnnotationNode declaration = null;
            boolean bake = false;
            for (var annotation : method.visibleAnnotations) {
                if (GETTER.equals(annotation.desc)) declaration = annotation;
                if (BAKE.equals(annotation.desc)) bake = true;
            }
            if (declaration == null) {
                if (bake && !matches(method, BAKE_TYPE, Void.class)) {
                    throw new IllegalArgumentException("无效的烘焙声明 " + method.name + method.desc);
                }
                continue;
            }
            if (bake) throw new IllegalArgumentException("普通读取方法不能声明烘焙 " + method.name);
            Getter getter = Getter.parse(moduleKey, method, declaration);
            if (!getter.allowedOn(storageSide)) {
                throw new IllegalArgumentException("读取方法与存储类归属端不兼容 " + method.name);
            }
            if (serverTable != (getter.side != Side.CLIENT)) continue;
            var shape = PathTree.shape(getter.key.substring(moduleKey.length() + 1));
            Getter previous = getters.putIfAbsent(shape, getter);
            if (previous != null) {
                throw new IllegalArgumentException("读取路径冲突 " + previous.key + " / " + getter.key);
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
                    default -> throw new IllegalArgumentException("未知的读取声明属性 " + annotation.values.get(i));
                }
            }
            if (key == null || key.isBlank() || side == null) {
                throw new IllegalArgumentException("缺少读取键或归属端 " + method.name);
            }
            boolean watch = Type.getArgumentCount(method.desc) == 2;
            boolean async = Type.getReturnType(method.desc).equals(Type.getType(CompletionStage.class));
            var type = MethodType.methodType(async ? CompletionStage.class : DataObject.class, DataObject.class);
            if (watch) type = type.appendParameterTypes(DirtyMarkTransfer.class);
            if (!matches(method, type, DataObject.class)) {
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

package org.blackhuhu.commandsystem.register_list;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.modscan.ModAnnotation;
import net.neoforged.neoforge.common.util.Lazy;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.AutoRegistry;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.path.PathTree;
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
import java.util.HashMap;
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
    private static final String GETTER = Type.getDescriptor(DataGetter.class);
    private static final String BAKE = Type.getDescriptor(Bake.class);
    private static final MethodType BAKE_TYPE = MethodType.methodType(CompletionStage.class, Cache.class);
    private static final MethodType FILE_TYPE = MethodType.methodType(DataObject.class, FileSource.Snapshot.class);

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
        var clientPaths = new HashMap<String, Set<List<String>>>();
        local.entries.forEach((key, entry) -> install(registry, key, entry, side, clientPaths));
        if (side == Side.CLIENT) {
            server.entries.forEach((key, entry) -> install(registry, key, entry, Side.COMMON, clientPaths));
        }
    }

    /** COMMON 分支仅提取请求桩，不向客户端登记服务端类型提供方或方法句柄。 */
    private void install(DatabaseRegistryImpl registry, String moduleKey,
                         VersionManager.Entry<Side> entry, Side target, Map<String, Set<List<String>>> clientPaths) {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        String path = entry.member().replace('.', '/') + ".class";
        try (var stream = loader.getResourceAsStream(path)) {
            if (moduleKey.indexOf(':') >= 0) throw new IllegalArgumentException("存储键不能含冒号");
            if (stream == null) throw new IOException("找不到存储类 " + path);
            var node = new ClassNode();
            new ClassReader(stream).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            var getters = declarations(node, moduleKey, entry.declaration());
            if (getters.values().stream().anyMatch(getter -> FILE_TYPE.equals(getter.type))
                    && !fileSource(loader, node.interfaces, node.superName, new HashSet<>())) {
                throw new IllegalArgumentException("文件处理方法所属存储须实现 FileSource");
            }
            getters.values().removeIf(getter -> getter.side != target
                    && !(target == Side.SERVER && getter.side == Side.COMMON));
            if (target == Side.CLIENT) clientPaths.put(moduleKey, Set.copyOf(getters.keySet()));
            if (target == Side.COMMON) {
                // 两端胜出类可能不同。先检查该存储的全部请求桩，避免冲突时留下部分远端入口。
                var local = clientPaths.getOrDefault(moduleKey, Set.of());
                for (var shape : getters.keySet()) {
                    if (local.contains(shape)) {
                        throw new IllegalArgumentException("请求桩与本地路径冲突 " + getters.get(shape).key);
                    }
                }
                for (Getter getter : getters.values()) registry.registerProxy(getter.key, getter.watch);
                return;
            }
            Lazy<Class<? extends Module>> type = Lazy.of(() -> resolve(entry.member(), loader));
            registry.registerDatabaseMethod(moduleKey, type::get);
            String provider = entry.provider() + "@" + entry.implementationVersion() + "/" + entry.member();
            for (Getter getter : getters.values()) {
                getter.bind(registry, type, provider);
                if (getter.side == Side.COMMON) registry.exposeCommon(getter.key);
            }
        } catch (IOException | RuntimeException failure) {
            throw new IllegalArgumentException("装配数据库模块失败 " + moduleKey + " / " + entry.member(), failure);
        }
    }

    /** 只读类型层次的类头，包含 Indexed 等间接实现，不解析或初始化实现类。 */
    private static boolean fileSource(ClassLoader loader, Iterable<String> interfaces, String parent,
                                      Set<String> seen) throws IOException {
        for (String type : interfaces) {
            if (fileSource(loader, type, seen)) return true;
        }
        return fileSource(loader, parent, seen);
    }

    private static boolean fileSource(ClassLoader loader, String type, Set<String> seen) throws IOException {
        if (type == null || type.startsWith("java/") || !seen.add(type)) return false;
        if (type.equals(Type.getInternalName(FileSource.class))) return true;
        try (var stream = loader.getResourceAsStream(type + ".class")) {
            if (stream == null) return false;
            var header = new ClassReader(stream);
            return fileSource(loader, List.of(header.getInterfaces()), header.getSuperName(), seen);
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
    private Map<List<String>, Getter> declarations(ClassNode node, String moduleKey, Side storageSide) {
        if ((node.access & ACC_ABSTRACT) != 0 || node.methods.stream()
                .noneMatch(method -> method.name.equals("<init>") && method.desc.equals("()V"))) {
            throw new IllegalArgumentException("存储须为具有无参构造器的具体类");
        }
        Map<List<String>, Getter> getters = new LinkedHashMap<>();
        for (MethodNode method : node.methods) {
            if (method.visibleAnnotations == null || (method.access & (ACC_SYNTHETIC | ACC_BRIDGE)) != 0) continue;
            AnnotationNode declaration = null;
            Baking bake = Baking.NONE;
            for (var annotation : method.visibleAnnotations) {
                if (GETTER.equals(annotation.desc)) declaration = annotation;
                if (BAKE.equals(annotation.desc)) bake = Baking.parse(annotation, method.name);
            }
            if (declaration == null) {
                if (bake.enabled && !matches(method, BAKE_TYPE, Void.class)) {
                    throw new IllegalArgumentException("无效的烘焙声明 " + method.name + method.desc);
                }
                continue;
            }
            Getter getter = Getter.parse(moduleKey, method, declaration, bake);
            if (!getter.allowedOn(storageSide)) {
                throw new IllegalArgumentException("读取方法与存储类归属端不兼容 " + method.name);
            }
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

    /** ASM 只提供显式填写的属性，省略的值沿用 Bake 的默认值。 */
    private record Baking(boolean enabled, boolean preload, boolean persistent, int version) {
        static final Baking NONE = new Baking(false, false, false, 1);

        static Baking parse(AnnotationNode annotation, String method) {
            boolean preload = true;
            boolean persistent = true;
            int version = 1;
            for (int i = 0; annotation.values != null && i < annotation.values.size(); i += 2) {
                Object value = annotation.values.get(i + 1);
                switch ((String) annotation.values.get(i)) {
                    case "preload" -> preload = (boolean) value;
                    case "persistent" -> persistent = (boolean) value;
                    case "version" -> version = (int) value;
                }
            }
            if (version <= 0) throw new IllegalArgumentException("烘焙版本须为正整数 " + method);
            return new Baking(true, preload, persistent, version);
        }
    }

    private record Getter(String key, String name, Side side, boolean watch, MethodType type, Baking bake) {
        static Getter parse(String moduleKey, MethodNode method, AnnotationNode annotation, Baking bake) {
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
            if (matches(method, FILE_TYPE, DataObject.class)) {
                if (side == Side.COMMON) {
                    throw new IllegalArgumentException("文件处理方法只能在本端读取 " + method.name);
                }
                return new Getter(moduleKey + ":" + key, method.name, side, false, FILE_TYPE, bake);
            }
            if (bake.enabled) throw new IllegalArgumentException("普通读取方法不能声明烘焙 " + method.name);
            boolean watch = Type.getArgumentCount(method.desc) == 2;
            boolean async = Type.getReturnType(method.desc).equals(Type.getType(CompletionStage.class));
            var type = MethodType.methodType(async ? CompletionStage.class : DataObject.class, DataObject.class);
            if (watch) type = type.appendParameterTypes(DirtyMarkTransfer.class);
            if (!matches(method, type, DataObject.class)) {
                throw new IllegalArgumentException("无效的数据获取声明 " + method.name + method.desc);
            }
            return new Getter(moduleKey + ":" + key, method.name, side, watch, type, bake);
        }

        boolean allowedOn(Side storageSide) {
            return switch (storageSide) {
                case CLIENT -> side == Side.CLIENT;
                case SERVER -> side != Side.CLIENT;
                case COMMON -> true;
            };
        }

        void bind(DatabaseRegistryImpl registry, Lazy<Class<? extends Module>> owner, String provider) {
            Lazy<MethodHandle> method = Lazy.of(() -> {
                var storage = owner.get();
                try {
                    return MethodHandles.privateLookupIn(storage, MethodHandles.lookup()).findVirtual(storage, name, type);
                } catch (ReflectiveOperationException failure) {
                    throw new IllegalStateException("无法解析数据库读取方法 " + key + " / " + name, failure);
                }
            });
            if (FILE_TYPE.equals(type)) {
                registry.registerFileProcessor(key, bake.enabled, bake.preload, bake.persistent,
                        bake.version, provider, (storage, file) -> call(method.get(), storage, file, null));
            } else if (type.returnType() == CompletionStage.class) {
                if (watch) registry.registerAsyncDataGetter(key, (s, a, d) -> call(method.get(), s, a, d));
                else registry.registerAsyncDataGetter(key, (s, a) -> call(method.get(), s, a, null));
            } else {
                if (watch) registry.registerDataGetter(key, (s, a, d) -> call(method.get(), s, a, d));
                else registry.registerDataGetter(key, (s, a) -> call(method.get(), s, a, null));
            }
        }

        /** 只捕获未绑定的方法句柄。接收实例由注册表在每次读取时选择。 */
        @SuppressWarnings("unchecked")
        private <R> R call(MethodHandle method, Module storage, Object args, DirtyMarkTransfer dirty) {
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

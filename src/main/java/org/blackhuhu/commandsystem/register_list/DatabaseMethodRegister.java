package org.blackhuhu.commandsystem.register_list;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.modscan.ModAnnotation;
import net.neoforged.neoforge.common.util.Lazy;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.AutoRegistry;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.FileModule;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.sub_system.command_system.CommandSystem;
import org.blackhuhu.commandsystem.api.sub_system.command_system.RegisterCommandSystemMethod;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.RegisterControlPackMethod;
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
import java.util.ArrayList;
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
    private static final Map<Type, String> FILE_ROOTS = Map.of(
            Type.getType(RegisterCommandSystemMethod.class), CommandSystem.KEY,
            Type.getType(RegisterControlPackMethod.class), ControlPack.KEY);

    private static final class Declarations {
        final Map<String, VersionManager.Entry<Side>> entries = new LinkedHashMap<>();
        final VersionManager<String, Side> versions;

        Declarations(String path) {
            versions = new VersionManager<>(path, entries);
        }
    }

    /** 同一端的父存储和各个文件根下的子项分别选版，扫描时无需父模块先出现。 */
    private static final class Tables {
        final Declarations stores;
        final Map<String, Declarations> children = new LinkedHashMap<>();
        final String path;

        Tables(String path) {
            this.path = path;
            stores = new Declarations(path);
        }

        void register(String root, String key, VersionManager.Entry<Side> entry) {
            var table = root == null ? stores
                    : children.computeIfAbsent(root, name -> new Declarations(path + "/" + name));
            table.versions.register(key, entry);
        }
    }

    private final Tables client = new Tables("client/database");
    private final Tables server = new Tables("server/database");

    @Override
    public void register(ModFileScanData.AnnotationData data, Dist dist, String modId, String version) {
        String root = FILE_ROOTS.get(data.annotationType());
        String key = (String) data.annotationData().get("key");
        Side side = Side.valueOf(((ModAnnotation.EnumHolder) data.annotationData().get("side")).value());
        var entry = new VersionManager.Entry<>(version, modId, data.clazz().getClassName(), side);
        if (side != Side.SERVER && dist == Dist.CLIENT) client.register(root, key, entry);
        if (side != Side.CLIENT) server.register(root, key, entry);
    }

    public void install(Side side, DatabaseRegistryImpl registry) {
        Objects.requireNonNull(registry);
        if (Objects.requireNonNull(side) == Side.COMMON) throw new IllegalArgumentException("需要具体的运行端");
        var occupied = new HashMap<String, Map<List<String>, String>>();
        install(registry, side == Side.CLIENT ? client : server, side, occupied);
        if (side == Side.CLIENT) install(registry, server, Side.COMMON, occupied);
    }

    /** 每个根先合并检查父子声明，再发布整组。本地表已发布后，单独核验同根的全部请求桩。 */
    private void install(DatabaseRegistryImpl registry, Tables tables, Side target,
                         Map<String, Map<List<String>, String>> occupied) {
        for (String root : tables.children.keySet()) {
            if (!tables.stores.entries.containsKey(root)) throw new IllegalArgumentException("未登记的文件根 " + root);
        }
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        tables.stores.entries.forEach((root, entry) -> {
            var children = tables.children.get(root);
            var group = new ArrayList<Plan>();
            group.add(scan(loader, root, null, entry, children == null ? null : FileModule.class));
            if (children != null) {
                children.entries.forEach((key, child) -> group.add(scan(loader, root, key, child, Module.class)));
            }
            var paths = occupied.computeIfAbsent(root, ignored -> new HashMap<>());
            for (Plan plan : group) plan.select(target, paths);
            for (Plan plan : group) plan.publish(registry, loader, root, target);
        });
    }

    private Plan scan(ClassLoader loader, String root, String child, VersionManager.Entry<Side> entry,
                      Class<?> required) {
        String path = entry.member().replace('.', '/') + ".class";
        try (var stream = loader.getResourceAsStream(path)) {
            if (root.indexOf(':') >= 0 || child != null && child.indexOf(':') >= 0) {
                throw new IllegalArgumentException("存储键和子模块键不能含冒号");
            }
            if (stream == null) throw new IOException("找不到存储类 " + path);
            var node = new ClassNode();
            new ClassReader(stream).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            var getters = declarations(node, root, entry.declaration());
            // 子模块只接收快照，文件能力由父根提供。独立存储仍需自行实现 FileSource。
            if (required == null && getters.values().stream().anyMatch(getter -> FILE_TYPE.equals(getter.type))) {
                required = FileSource.class;
            }
            if (required != null && !implementsType(loader, Type.getInternalName(required),
                    node.interfaces, node.superName, new HashSet<>())) {
                throw new IllegalArgumentException("注册类须实现 " + required.getSimpleName());
            }
            return new Plan(child, entry, getters);
        } catch (IOException | RuntimeException failure) {
            throw new IllegalArgumentException("装配数据库模块失败 " + root + " / " + entry.member(), failure);
        }
    }

    private record Plan(String child, VersionManager.Entry<Side> entry, Map<List<String>, Getter> getters) {
        void select(Side target, Map<List<String>, String> paths) {
            getters.values().removeIf(getter -> getter.side != target
                    && !(target == Side.SERVER && getter.side == Side.COMMON));
            getters.forEach((shape, getter) -> {
                String owner = entry.member() + " / " + getter.key;
                String previous = paths.putIfAbsent(shape, owner);
                if (previous != null) throw new IllegalArgumentException("读取路径冲突 " + previous + " / " + owner);
            });
        }

        void publish(DatabaseRegistryImpl registry, ClassLoader loader, String root, Side target) {
            // 客户端只登记远端请求桩，不能留下服务端类型提供方或方法句柄。
            if (target == Side.COMMON) {
                for (Getter getter : getters.values()) registry.registerProxy(getter.key, getter.watch);
                return;
            }
            String member = entry.member();
            Lazy<Class<? extends Module>> type = Lazy.of(() -> resolve(member, loader));
            if (child == null) {
                registry.registerDatabaseMethod(root, type::get);
            } else {
                registry.registerFileModule(root, child, type::get, getters.values().stream().map(Getter::key).toList());
            }
            String provider = entry.provider() + "@" + entry.implementationVersion() + "/" + member;
            for (Getter getter : getters.values()) {
                getter.bind(registry, type, provider);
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

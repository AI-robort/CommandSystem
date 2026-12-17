package org.blackhuhu.commandsystem.register_list;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.modscan.ModAnnotation;
import net.neoforged.neoforge.common.util.Lazy;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.AutoRegistry;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.identity.DatabaseIdentity;
import org.blackhuhu.commandsystem.api.database.bridge.DataHandle;
import org.blackhuhu.commandsystem.api.database.bridge.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.database.BakeRegistry;
import org.blackhuhu.commandsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.database.path.PathTree;
import org.blackhuhu.commandsystem.util.MemberScan;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.version.VersionManager;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

import java.lang.annotation.Annotation;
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
import static org.objectweb.asm.Opcodes.ACC_STATIC;

/** 按端选择版本，只检查胜出类的字节码。存储类型和读取函数在首次使用时解析。 */
public final class DatabaseMethodRegister implements AutoRegistry.VersionedRegistryHandler {
    private static final String HANDLE = Type.getDescriptor(RegisterDataHandle.class);
    private static final MethodType HANDLE_TYPE = MethodType.methodType(DataHandle.class,
            DatabaseIdentity.class, DataObject.class, DataHandle.Builder.class);
    private static final String GETTER = Type.getDescriptor(DataGetter.class);
    private static final String BAKE = Type.getDescriptor(Bake.class);
    private static final MethodType BAKE_TYPE = MethodType.methodType(CompletionStage.class, Cache.class);
    private static final DatabaseMethodRegister SCANNED = new DatabaseMethodRegister();

    static void onScan(ModFileScanData.AnnotationData data, Dist dist, String modId, String version) {
        SCANNED.register(data, dist, modId, version);
    }

    static void registerGetters(Class<? extends Annotation> annotation, Dist dist) {
        SCANNED.scanGetters(annotation, dist);
    }

    static void registerHandles(Class<? extends Annotation> annotation, Dist dist) {
        SCANNED.scanHandles(annotation, dist);
    }

    static void registerBakeMethods(Class<? extends Annotation> annotation, Dist dist) {
        SCANNED.scanBakeMethods(annotation, dist);
    }

    /** 每个运行时只向本端主表装配一次，账号共用声明。 */
    public static void installDatabase(Side side, DatabaseRegistryImpl registry) {
        if (!AutoRegistry.isReady()) throw new IllegalStateException("自动注册尚未完成");
        SCANNED.install(side, registry);
    }

    private static final class Declarations {
        final Map<String, VersionManager.Entry<Side>> entries = new LinkedHashMap<>();
        final VersionManager<String, Side> versions;
        final Map<String, Map<List<String>, Getter>> getters = new LinkedHashMap<>();
        final Map<String, Map<String, String>> handles = new LinkedHashMap<>();
        final BakeRegistry bakes = new BakeRegistry();

        Declarations(String path) {
            versions = new VersionManager<>(path, entries);
        }
    }

    private final Declarations client = new Declarations("client/database");
    private final Declarations server = new Declarations("server/database");

    private final List<Getter> proxies = new ArrayList<>();
    private final Set<Class<? extends Annotation>> pending =
            new HashSet<>(List.of(DataGetter.class, RegisterDataHandle.class, Bake.class));
    private MemberScan scan;

    @Override
    public void register(ModFileScanData.AnnotationData data, Dist dist, String modId, String version) {
        if (scan != null || pending.isEmpty()) throw new IllegalStateException("存储选版已结束");
        var values = data.annotationData();
        Side side = Side.valueOf(((ModAnnotation.EnumHolder) values.get("side")).value());
        boolean forClient = dist == Dist.CLIENT && side != Side.SERVER;
        boolean forServer = side != Side.CLIENT;
        if (!forClient && !forServer) return;
        String member = data.clazz().getClassName();
        String key = (String) values.get("key");
        var entry = new VersionManager.Entry<>(version, modId, member, side);
        if (forClient) client.versions.register(key, entry);
        if (forServer) server.versions.register(key, entry);
    }

    @FunctionalInterface
    private interface Indexer {
        void index(Declarations table, String key, ClassNode node);
    }

    /** 三种方法共用胜出类的字节码，最后一个下属处理器完成后只保留各表的声明。 */
    private void index(Class<? extends Annotation> annotation, Dist dist, Indexer indexer) {
        if (!pending.contains(annotation)) throw new IllegalStateException("未知或已登记的存储方法 " + annotation);
        if (scan == null) scan = new MemberScan();
        if (dist == Dist.CLIENT) index(client, indexer);
        index(server, indexer);
        pending.remove(annotation);
        if (pending.isEmpty()) scan = null;
    }

    private void index(Declarations table, Indexer indexer) {
        table.entries.forEach((key, entry) -> {
            try {
                if (key.indexOf(':') >= 0) throw new IllegalArgumentException("存储键不能含冒号 " + key);
                indexer.index(table, key, scan.read(entry.member()));
            } catch (RuntimeException failure) {
                throw new IllegalArgumentException("登记数据库方法失败 " + key + " / " + entry.member(), failure);
            }
        });
    }

    public void scanGetters(Class<? extends Annotation> annotation, Dist dist) {
        if (annotation != DataGetter.class) throw new IllegalArgumentException("读取注解错误");
        index(annotation, dist, (table, key, node) -> {
            var getters = declarations(node, key, table.entries.get(key).declaration(), table == server);
            table.getters.put(key, getters);
            if (table != server || dist != Dist.CLIENT) return;
            var local = client.getters.getOrDefault(key, Map.of());
            getters.forEach((shape, getter) -> {
                if (getter.side != Side.COMMON) return;
                if (local.containsKey(shape))
                    throw new IllegalArgumentException("读取路径冲突 " + local.get(shape).key + " / " + getter.key);
                proxies.add(getter);
            });
        });
    }

    public void scanHandles(Class<? extends Annotation> annotation, Dist dist) {
        if (annotation != RegisterDataHandle.class) throw new IllegalArgumentException("句柄注解错误");
        index(annotation, dist, (table, key, node) -> {
            Map<String, String> methods = new LinkedHashMap<>();
            for (var method : node.methods) {
                var spec = MemberScan.annotation(method, HANDLE);
                if (spec == null) continue;
                if (!matches(method, HANDLE_TYPE, DataHandle.class) || spec.values == null
                        || spec.values.size() != 2 || !"key".equals(spec.values.getFirst())
                        || !(spec.values.getLast() instanceof String name) || name.isBlank() || name.contains(":")
                        || methods.putIfAbsent(name, method.name) != null) {
                    throw new IllegalArgumentException("句柄键重复或签发方法无效 " + node.name + "." + method.name);
                }
            }
            if (!methods.isEmpty() && !scan.implementsType(node, Module.class))
                throw new IllegalArgumentException("句柄签发方法需要数据库存储 " + key);
            table.handles.put(key, methods);
        });
    }

    public void scanBakeMethods(Class<? extends Annotation> annotation, Dist dist) {
        if (annotation != Bake.class) throw new IllegalArgumentException("烘焙注解错误");
        index(annotation, dist, (table, key, node) -> {
            List<String> methods = new ArrayList<>();
            for (var method : node.methods) {
                if (MemberScan.annotation(method, BAKE) == null) continue;
                if (MemberScan.annotation(method, GETTER) != null || !matches(method, BAKE_TYPE, Void.class))
                    throw new IllegalArgumentException("无效的烘焙声明 " + method.name + method.desc);
                methods.add(method.name);
            }
            table.bakes.register(key, methods);
        });
    }

    /** 这里只装配已登记的声明。类和方法句柄仍在实际使用时才解析。 */
    public void install(Side side, DatabaseRegistryImpl registry) {
        Objects.requireNonNull(registry);
        if (!pending.isEmpty()) throw new IllegalStateException("存储方法尚未完成登记");
        if (Objects.requireNonNull(side) == Side.COMMON) throw new IllegalArgumentException("需要具体的运行端");
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        var table = side == Side.CLIENT ? client : server;
        table.entries.forEach((key, entry) -> {
            Lazy<Class<? extends Module>> type = Lazy.of(() -> resolve(entry.member(), loader));
            registry.registerDatabaseMethod(key, type::get, table.bakes);
            table.handles.get(key).forEach((name, method) -> bindHandle(registry, type, key + ":" + name, method));
            for (var getter : table.getters.get(key).values()) {
                getter.bind(registry, type);
                if (getter.side == Side.COMMON) registry.exposeCommon(getter.key);
            }
        });
        if (side == Side.CLIENT) proxies.forEach(getter -> registry.registerProxy(getter.key, getter.watch));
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
        registry.registerDataHandle(key, (storage, identity, request, builder) -> {
            try {
                return (DataHandle) method.get().invoke(storage, identity, request, builder);
            } catch (RuntimeException | Error failure) {
                throw failure;
            } catch (Throwable failure) {
                throw new CompletionException(failure);
            }
        });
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
            var declaration = MemberScan.annotation(method, GETTER);
            if (declaration == null) continue;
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

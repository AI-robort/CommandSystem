package org.blackhuhu.commandsystem.register_list;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.modscan.ModAnnotation;
import net.neoforged.neoforge.common.util.Lazy;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.handle.DataHandleProvider;
import org.blackhuhu.commandsystem.api.database.handle.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.AutoRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.infrastructure.RegistrationFactory;
import org.blackhuhu.commandsystem.version.VersionManager;
import org.blackhuhu.commandsystem.version.VersionManager.Entry;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

/** 工厂和句柄各有一套分端版本表。扫描只比较声明，装配逻辑端时才解析胜出的类。 */
final class DatabaseRegister<T> implements AutoRegistry.VersionedRegistryHandler {
    record Factory(Class<? extends DataStorage> type, Supplier<? extends DataStorage> create) {}
    record Handle(DataHandleProvider provider, Bake bake, boolean localOnly) {}

    static final DatabaseRegister<Factory> FACTORIES = new DatabaseRegister<>("factory", DatabaseRegister::factory);
    static final DatabaseRegister<Handle> HANDLES = new DatabaseRegister<>("handle", DatabaseRegister::handle);

    private final Map<String, Entry<Lazy<T>>> client = new LinkedHashMap<>();
    private final Map<String, Entry<Lazy<T>>> server = new LinkedHashMap<>();
    private final VersionManager<String, Lazy<T>> clientVersions;
    private final VersionManager<String, Lazy<T>> serverVersions;
    private final Function<Class<?>, T> resolve;

    private DatabaseRegister(String kind, Function<Class<?>, T> resolve) {
        this.resolve = resolve;
        clientVersions = new VersionManager<>(Side.CLIENT.directory() + "/database/" + kind, client);
        serverVersions = new VersionManager<>(Side.SERVER.directory() + "/database/" + kind, server);
    }

    @Override public void register(ModFileScanData.AnnotationData data, Dist dist, String modId, String version) {
        var spec = data.annotationData();
        String key = (String) spec.get("value");
        Side side = spec.get("side") instanceof ModAnnotation.EnumHolder value
                ? Side.valueOf(value.value()) : Side.COMMON;
        String owner = data.clazz().getClassName();
        var candidate = new Entry<>(version, modId, owner, Lazy.of(() -> resolve.apply(load(owner))));
        if (side != Side.CLIENT) serverVersions.register(key, candidate);
        if (dist == Dist.CLIENT && side != Side.SERVER) clientVersions.register(key, candidate);
    }

    void install(Side side, Map<String, T> target) {
        var selected = switch (side) {
            case CLIENT -> client;
            case SERVER -> server;
            case COMMON -> throw new IllegalArgumentException("需要明确的数据库逻辑端");
        };
        selected.forEach((key, entry) -> target.put(key, entry.declaration().get()));
    }

    private static Class<?> load(String name) {
        try {
            return Class.forName(name, false, Thread.currentThread().getContextClassLoader());
        } catch (ClassNotFoundException e) {
            throw new IllegalArgumentException("找不到数据库注册类 " + name, e);
        }
    }

    private static Factory factory(Class<?> type) {
        var storage = type.asSubclass(DataStorage.class);
        return new Factory(storage, RegistrationFactory.factory(storage));
    }

    private static final MethodType SIGNATURE = MethodType.methodType(DataHandle.class,
            DataTable.class, String.class, DataObject.class);
    private static final MethodType WITHOUT_KEY = SIGNATURE.dropParameterTypes(1, 2);

    private static Handle handle(Class<?> type) {
        Method target = null;
        for (var method : type.getDeclaredMethods()) {
            if (!method.getName().equals("getHandle") || !Modifier.isStatic(method.getModifiers())
                    || method.isSynthetic() || method.isBridge()) continue;
            var signature = MethodType.methodType(method.getReturnType(), method.getParameterTypes());
            if (!signature.equals(SIGNATURE) && !signature.equals(WITHOUT_KEY)) continue;
            if (target != null) throw new IllegalArgumentException("句柄类只能声明一个签发入口 " + type.getName());
            target = method;
        }
        if (target == null) throw new IllegalArgumentException(
                "句柄类须声明 static DataHandle getHandle(DataTable, [String,] DataObject) " + type.getName());
        try {
            if (!target.trySetAccessible()) throw new IllegalAccessException(target.toString());
            var method = MethodHandles.lookup().unreflect(target);
            var call = method.type().equals(SIGNATURE) ? method : MethodHandles.dropArguments(method, 1, String.class);
            DataHandleProvider provider = (table, key, data) -> {
                try {
                    return (DataHandle) call.invokeExact(table, key, data);
                } catch (RuntimeException | Error error) {
                    throw error;
                } catch (Throwable error) {
                    throw new IllegalStateException("签发失败 " + key, error);
                }
            };
            return new Handle(provider, target.getDeclaredAnnotation(Bake.class),
                    type.getDeclaredAnnotation(RegisterDataHandle.class).localOnly());
        } catch (IllegalAccessException e) {
            throw new IllegalArgumentException("无法访问句柄 " + target, e);
        }
    }
}

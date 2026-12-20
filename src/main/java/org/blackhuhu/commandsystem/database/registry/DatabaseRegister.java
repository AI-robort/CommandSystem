package org.blackhuhu.commandsystem.database.registry;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.modscan.ModAnnotation;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.handle.DataHandleProvider;
import org.blackhuhu.commandsystem.api.database.handle.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.util.MemberScan;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.infrastructure.RegistrationFactory;
import org.blackhuhu.commandsystem.version.VersionManager;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;

import java.lang.annotation.Annotation;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Modifier;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/** 两阶段自动注册。只装配胜出类，独立服务端在加载类之前排除客户端声明。 */
public final class DatabaseRegister {
    private static final MethodType SIGNATURE = MethodType.methodType(DataHandle.class,
            DataTable.class, String.class, DataObject.class);
    private static final MethodType WITHOUT_KEY = SIGNATURE.dropParameterTypes(1, 2);
    private static final DatabaseRegister CLIENT = new DatabaseRegister(Side.CLIENT);
    private static final DatabaseRegister SERVER = new DatabaseRegister(Side.SERVER);
    private final Side side;
    private final Map<String, VersionManager.Entry<String>> classes = new LinkedHashMap<>();
    private final VersionManager<String, String> versions;
    private final Map<String, Factory> factories = new LinkedHashMap<>();
    private final Map<String, Handle> handles = new LinkedHashMap<>();

    record Factory(Class<? extends DataStorage> type, Supplier<? extends DataStorage> create) {}
    record Handle(DataHandleProvider provider, Bake bake) {}

    private DatabaseRegister(Side side) {
        this.side = side;
        versions = new VersionManager<>(side.directory() + "/database", classes);
    }

    public static void onScan(ModFileScanData.AnnotationData data, Dist dist, String modId, String version) {
        var entry = data.annotationData();
        var key = (String) entry.get("value");
        Side side = entry.get("side") instanceof ModAnnotation.EnumHolder value
                ? Side.valueOf(value.value()) : Side.COMMON;
        var owner = data.clazz().getClassName();
        var candidate = new VersionManager.Entry<>(version, modId, owner, owner);
        if (side != Side.CLIENT) SERVER.versions.register(key, candidate);
        if (dist == Dist.CLIENT && side != Side.SERVER) CLIENT.versions.register(key, candidate);
    }

    public static void onMembers(Class<? extends Annotation> annotation, Dist dist) throws ReflectiveOperationException {
        var scan = new MemberScan();
        SERVER.collect(scan);
        if (dist == Dist.CLIENT) CLIENT.collect(scan);
    }

    private void collect(MemberScan scan) throws ReflectiveOperationException {
        for (var entry : classes.entrySet()) {
            var owner = entry.getValue().member();
            var node = scan.read(owner);
            var type = Class.forName(owner, false, Thread.currentThread().getContextClassLoader());
            if (DataStorage.class.isAssignableFrom(type)) {
                var storage = type.asSubclass(DataStorage.class);
                factories.put(entry.getKey(), new Factory(storage, RegistrationFactory.factory(storage)));
            }
            for (var method : node.methods) {
                var spec = MemberScan.annotation(method, Type.getDescriptor(RegisterDataHandle.class));
                if (spec == null || !onSide(spec)) continue;
                boolean keyed = SIGNATURE.descriptorString().equals(method.desc);
                if (!Modifier.isStatic(method.access) || (!keyed && !WITHOUT_KEY.descriptorString().equals(method.desc)))
                    throw new IllegalArgumentException("句柄方法须为 static DataHandle (DataTable, [String,] DataObject) "
                            + owner + "." + method.name);
                var target = type.getDeclaredMethod(method.name, (keyed ? SIGNATURE : WITHOUT_KEY).parameterArray());
                if (!target.trySetAccessible()) throw new IllegalArgumentException("无法访问句柄 " + target);
                String key = target.getDeclaredAnnotation(RegisterDataHandle.class).value();
                if (key.isBlank()) throw new IllegalArgumentException("空句柄键 " + target);
                var unbound = MethodHandles.lookup().unreflect(target);
                var call = keyed ? unbound : MethodHandles.dropArguments(unbound, 1, String.class);
                DataHandleProvider provider = (table, name, data) -> {
                    try {
                        return (DataHandle) call.invokeExact(table, name, data);
                    } catch (RuntimeException | Error error) {
                        throw error;
                    } catch (Throwable error) {
                        throw new IllegalStateException("签发失败 " + key, error);
                    }
                };
                handles.put(key, new Handle(provider, target.getDeclaredAnnotation(Bake.class)));
            }
        }
    }

    private boolean onSide(AnnotationNode annotation) {
        for (int i = 0; i < annotation.values.size(); i += 2) {
            if ("side".equals(annotation.values.get(i))) {
                var declared = Side.valueOf(((String[]) annotation.values.get(i + 1))[1]);
                return declared == Side.COMMON || declared == side;
            }
        }
        return true;
    }

    static void install(Side side, Map<String, Factory> factories, Map<String, Handle> handles) {
        var source = switch (side) {
            case CLIENT -> CLIENT;
            case SERVER -> SERVER;
            case COMMON -> throw new IllegalArgumentException("需要明确的数据库逻辑端");
        };
        factories.putAll(source.factories);
        handles.putAll(source.handles);
    }
}

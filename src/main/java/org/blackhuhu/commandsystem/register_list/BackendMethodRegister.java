package org.blackhuhu.commandsystem.register_list;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.modscan.ModAnnotation;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.AutoRegistry;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry;
import org.blackhuhu.commandsystem.api.backend.Command;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.subsystem.backend.command.BackendRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.backend.command.ServerBackend;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.version.VersionManager;

import java.lang.invoke.MethodHandles;
import java.lang.reflect.Modifier;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/** 注册桥只在扫描期选择各端的模块版本。装配运行时才解析本端胜出类的指令。 */
public final class BackendMethodRegister implements AutoRegistry.VersionedRegistryHandler {
    private static final class Declarations {
        final Map<String, VersionManager.Entry<Side>> entries = new LinkedHashMap<>();
        final VersionManager<String, Side> versions;

        Declarations(String path) {
            versions = new VersionManager<>(path, entries);
        }
    }

    private final Declarations client = new Declarations("client/backend");
    private final Declarations server = new Declarations("server/backend");

    @Override
    public void register(ModFileScanData.AnnotationData data, Dist dist, String modId, String version) {
        String key = (String) data.annotationData().get("key");
        Side side = Side.valueOf(((ModAnnotation.EnumHolder) data.annotationData().get("side")).value());
        var entry = new VersionManager.Entry<>(version, modId, data.clazz().getClassName(), side);
        if (side != Side.SERVER && dist == Dist.CLIENT) client.versions.register(key, entry);
        if (side != Side.CLIENT) server.versions.register(key, entry);
    }

    /** 先登记各模块的懒加载句柄，再逐条登记该模块的指令并建立路径。 */
    public BackendRegistry create(Side side, DataObjectCodec objects, Supplier<Side> source,
                                  Supplier<ServerDatabaseRegistry> database) {
        if (Objects.requireNonNull(side) == Side.COMMON) throw new IllegalArgumentException("需要具体的运行端");
        var declarations = side == Side.CLIENT ? client : server;
        BackendRegistryImpl registry = side == Side.SERVER ? new ServerBackend(objects, source, database)
                : new BackendRegistryImpl(side, objects, source, database);
        declarations.entries.forEach((key, entry) -> {
            try {
                Class<? extends Module> type = Class.forName(entry.member(), false,
                        Thread.currentThread().getContextClassLoader()).asSubclass(Module.class);
                registry.registerBackendMethod(key, new ModuleHandle<>(type));
                var lookup = MethodHandles.privateLookupIn(type, MethodHandles.lookup());
                for (var method : type.getDeclaredMethods()) {
                    Command command = method.getDeclaredAnnotation(Command.class);
                    if (command == null || method.isBridge() || method.isSynthetic()) continue;
                    if (command.side() == Side.COMMON || Modifier.isStatic(method.getModifiers())) {
                        throw new IllegalArgumentException("指令须为实例方法，调用端须为 CLIENT 或 SERVER " + method);
                    }
                    if (entry.declaration() == Side.COMMON && command.side() != side) continue;
                    // 交给本端注册表统一校验注入参数，手动登记也遵循相同的调用端和执行端限制。
                    registry.registerCommand(command.template(), key, lookup.unreflect(method));
                }
            } catch (ReflectiveOperationException | RuntimeException failure) {
                throw new IllegalArgumentException("装配后端模块失败 " + key + " / " + entry.member(), failure);
            }
        });
        return registry;
    }
}

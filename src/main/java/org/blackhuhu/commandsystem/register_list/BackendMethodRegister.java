package org.blackhuhu.commandsystem.register_list;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.modscan.ModAnnotation;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.AutoRegistry;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry;
import org.blackhuhu.commandsystem.api.backend.Command;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandRoute;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.subsystem.backend.command.BackendRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.backend.command.ServerBackend;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.version.VersionManager;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;

import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Modifier;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/** 按执行端选版。本端装配未绑定的指令方法，对端只扫描允许本端发起的模板。 */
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
        // 独立服务端也需要客户端的胜出声明，以便校验 S2C 转发。只读取字节码。
        if (side != Side.SERVER) client.versions.register(key, entry);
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
                    registry.registerDeclared(command.template(), key, lookup.unreflect(method));
                }
            } catch (ReflectiveOperationException | RuntimeException failure) {
                throw new IllegalArgumentException("装配后端模块失败 " + key + " / " + entry.member(), failure);
            }
        });
        Side executor = side == Side.CLIENT ? Side.SERVER : Side.CLIENT;
        var opposite = executor == Side.CLIENT ? client : server;
        opposite.entries.forEach((key, entry) -> {
            if (entry.declaration() == executor) scanRemote(registry, key, entry.member(), side, executor);
        });
        return registry;
    }

    private static void scanRemote(BackendRegistryImpl registry, String key, String name, Side caller, Side executor) {
        String path = name.replace('.', '/') + ".class";
        try (var stream = Thread.currentThread().getContextClassLoader().getResourceAsStream(path)) {
            if (stream == null) throw new IOException("找不到模块 " + path);
            var node = new ClassNode();
            new ClassReader(stream).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            for (var method : node.methods) {
                if (method.visibleAnnotations == null || (method.access & (Opcodes.ACC_BRIDGE | Opcodes.ACC_SYNTHETIC)) != 0)
                    continue;
                for (var annotation : method.visibleAnnotations) {
                    if (!annotation.desc.equals(Type.getDescriptor(Command.class))) continue;
                    String template = null;
                    Side side = null;
                    for (int i = 0; i < annotation.values.size(); i += 2) {
                        Object value = annotation.values.get(i + 1);
                        switch ((String) annotation.values.get(i)) {
                            case "side" -> side = Side.valueOf(((String[]) value)[1]);
                            case "template" -> template = (String) value;
                        }
                    }
                    if (side != caller) continue;
                    var args = Type.getArgumentTypes(method.desc);
                    boolean watch = args.length > 0 && args[args.length - 1].equals(Type.getType(DirtyMarkTransfer.class));
                    registry.registerProxy(new CommandRoute(key, Objects.requireNonNull(template), caller, executor, watch));
                }
            }
        } catch (IOException failure) {
            throw new IllegalArgumentException("读取跨端指令声明失败 " + name, failure);
        }
    }
}

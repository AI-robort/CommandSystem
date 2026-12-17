package org.blackhuhu.commandsystem.register_list;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.modscan.ModAnnotation;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.AutoRegistry;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.Command;
import org.blackhuhu.commandsystem.api.backend.command.CommandFrame;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandRoute;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.backend.BackendRegistryImpl;
import org.blackhuhu.commandsystem.backend.command.CommandRuntime;
import org.blackhuhu.commandsystem.util.MemberScan;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.version.VersionManager;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.MethodNode;

import java.lang.annotation.Annotation;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletionStage;

/** 第一阶段按执行端选版，第二阶段只索引胜出类的指令。各运行时独立绑定本端句柄。 */
public final class BackendMethodRegister implements AutoRegistry.VersionedRegistryHandler {
    private static final BackendMethodRegister SCANNED = new BackendMethodRegister();

    static void onScan(ModFileScanData.AnnotationData data, Dist dist, String modId, String version) {
        SCANNED.register(data, dist, modId, version);
    }

    static void registerCommands(Class<? extends Annotation> annotation, Dist dist) {
        SCANNED.scanCommands(annotation, dist);
    }

    private static final class Declarations {
        final Map<String, VersionManager.Entry<Side>> entries = new LinkedHashMap<>();
        final VersionManager<String, Side> versions;
        final Map<String, List<CommandMethod>> methods = new LinkedHashMap<>();
        final List<CommandRoute> proxies = new ArrayList<>();

        Declarations(String path) {
            versions = new VersionManager<>(path, entries);
        }
    }

    private final Declarations client = new Declarations("client/backend");
    private final Declarations server = new Declarations("server/backend");
    private boolean indexed;

    @Override
    public void register(ModFileScanData.AnnotationData data, Dist dist, String modId, String version) {
        if (indexed) throw new IllegalStateException("后端选版已结束");
        Side side = Side.valueOf(((ModAnnotation.EnumHolder) data.annotationData().get("side")).value());
        String member = data.clazz().getClassName();
        String key = (String) data.annotationData().get("key");
        var entry = new VersionManager.Entry<>(version, modId, member, side);
        if (side != Side.SERVER) client.versions.register(key, entry);
        if (side != Side.CLIENT) server.versions.register(key, entry);
    }

    /** 二段扫描只读取字节码，独立服务端只需要客户端允许服务端发起的转发声明。 */
    public void scanCommands(Class<? extends Annotation> annotation, Dist dist) {
        if (annotation != Command.class) throw new IllegalArgumentException("未知后端方法注解 " + annotation);
        if (indexed) throw new IllegalStateException("后端指令已登记");
        var scan = new MemberScan();
        var clientPaths = new HashSet<List<String>>();
        var serverPaths = new HashSet<List<String>>();
        index(scan, Side.SERVER, server, client, serverPaths, clientPaths, dist);
        index(scan, Side.CLIENT, client, server, clientPaths, serverPaths, dist);
        indexed = true;
    }

    private static void index(MemberScan scan, Side executor, Declarations local, Declarations opposite,
                              Set<List<String>> localPaths, Set<List<String>> remotePaths, Dist dist) {
        boolean localRuntime = executor == Side.SERVER || dist == Dist.CLIENT;
        local.entries.forEach((key, entry) -> {
            if (!localRuntime && entry.declaration() == Side.COMMON) return;
            try {
                var node = scan.read(entry.member());
                var commands = new ArrayList<CommandMethod>();
                for (var method : node.methods) {
                    var spec = MemberScan.annotation(method, Type.getDescriptor(Command.class));
                    if (spec == null) continue;
                    var command = CommandMethod.parse(method, spec);
                    if (entry.declaration() == Side.COMMON && command.caller != executor) continue;
                    if (!localRuntime && command.caller == executor) continue;
                    command.validate(scan, executor);
                    var path = CommandRuntime.templatePath(command.template);
                    if (localRuntime) {
                        checkPath(localPaths, path, command.template);
                        commands.add(command);
                    }
                    if (command.caller != executor && (dist == Dist.CLIENT || command.caller == Side.SERVER)) {
                        checkPath(remotePaths, path, command.template);
                        opposite.proxies.add(new CommandRoute(key, command.template, command.caller, executor, command.watch));
                    }
                }
                if (localRuntime) local.methods.put(key, List.copyOf(commands));
            } catch (RuntimeException failure) {
                throw new IllegalArgumentException("注册后端指令失败 " + key + " / " + entry.member(), failure);
            }
        });
    }

    private static void checkPath(Set<List<String>> paths, List<String> path, String template) {
        if (!paths.add(path)) throw new IllegalArgumentException("指令路径冲突 " + template);
    }

    private record CommandMethod(String name, String descriptor, String template, Side caller, boolean watch) {
        static CommandMethod parse(MethodNode method, AnnotationNode annotation) {
            String template = null;
            Side caller = null;
            for (int i = 0; i < annotation.values.size(); i += 2) {
                Object value = annotation.values.get(i + 1);
                switch ((String) annotation.values.get(i)) {
                    case "side" -> caller = Side.valueOf(((String[]) value)[1]);
                    case "template" -> template = (String) value;
                }
            }
            if (caller == null || caller == Side.COMMON || template == null
                    || (method.access & (Opcodes.ACC_STATIC | Opcodes.ACC_ABSTRACT)) != 0)
                throw new IllegalArgumentException("指令须声明模板、具体调用端和实例方法 " + method.name);
            var args = Type.getArgumentTypes(method.desc);
            boolean watch = args.length > 0 && args[args.length - 1].equals(Type.getType(DirtyMarkTransfer.class));
            return new CommandMethod(method.name, method.desc, template, caller, watch);
        }

        void validate(MemberScan scan, Side executor) {
            var args = Type.getArgumentTypes(descriptor);
            int count = args.length - (watch ? 1 : 0);
            var result = Type.getReturnType(descriptor);
            if (count < 1 || count > 2 || !args[count - 1].equals(Type.getType(DataObject.class))
                    || !(result.equals(Type.getType(DataObject.class)) || result.equals(Type.getType(CompletionStage.class))
                    || scan.subtype(result, CompletionStage.class) || scan.subtype(result, DataObject.class)))
                throw new IllegalArgumentException("无效的指令签名 " + name + descriptor);
            if (count == 1 || args[0].equals(Type.getType(CommandFrame.class))) return;
            if (executor == Side.SERVER && args[0].equals(Type.getType(ServerDatabaseRegistry.class))) return;
            if (executor == Side.CLIENT && caller == Side.CLIENT && args[0].equals(Type.getType(RenderContext.class))) return;
            throw new IllegalArgumentException("无效的指令注入参数 " + name + descriptor);
        }
    }

    /** 启动时只把已选定的声明绑定到宿主提供的后端。 */
    public static void installBackend(Side side, BackendRegistryImpl backend) {
        if (!AutoRegistry.isReady()) throw new IllegalStateException("自动注册尚未完成");
        SCANNED.install(side, backend);
    }

    public void install(Side side, BackendRegistryImpl backend) {
        if (!indexed) throw new IllegalStateException("后端指令尚未登记");
        if (Objects.requireNonNull(side) == Side.COMMON) throw new IllegalArgumentException("需要具体的运行端");
        var declarations = side == Side.CLIENT ? client : server;
        var loader = Thread.currentThread().getContextClassLoader();
        declarations.methods.forEach((key, methods) -> {
            var entry = declarations.entries.get(key);
            try {
                var type = Class.forName(entry.member(), false, loader).asSubclass(Module.class);
                backend.registerBackendMethod(key, new ModuleHandle<>(type));
                var lookup = MethodHandles.privateLookupIn(type, MethodHandles.lookup());
                for (var method : methods) {
                    var signature = MethodType.fromMethodDescriptorString(method.descriptor, loader);
                    backend.registerDeclared(method.template, key, lookup.findVirtual(type, method.name, signature));
                }
            } catch (ReflectiveOperationException | RuntimeException failure) {
                throw new IllegalArgumentException("装配后端模块失败 " + key + " / " + entry.member(), failure);
            }
        });
        declarations.proxies.forEach(backend::registerProxy);
    }
}

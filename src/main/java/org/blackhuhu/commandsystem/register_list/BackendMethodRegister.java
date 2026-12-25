package org.blackhuhu.commandsystem.register_list;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.modscan.ModAnnotation;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.backend.CommandFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation.RegisterCommand;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation.RegisterCommand.Caller;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.BackendMethod;
import org.blackhuhu.commandsystem.backend.command.CommandTree.Route;
import org.blackhuhu.commandsystem.util.MemberScan;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.version.VersionManager;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.MethodNode;

import java.lang.annotation.Annotation;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** 注册时只扫描胜出类的字节码。只有执行端装配本地方法时才加载对应的业务类。 */
public final class BackendMethodRegister {
    private static final BackendMethodRegister CLIENT = new BackendMethodRegister(Side.CLIENT);
    private static final BackendMethodRegister SERVER = new BackendMethodRegister(Side.SERVER);
    private final Side side;
    private final Map<String, VersionManager.Entry<Side>> classes = new LinkedHashMap<>();
    private final VersionManager<String, Side> versions;
    private final Map<List<String>, Declaration> commands = new LinkedHashMap<>();

    public record Declaration(Route route, String owner, String method, String descriptor, Caller caller) {
        public String location() { return owner + "." + method + descriptor; }

        public Method resolve(Class<? extends BackendMethod> type) {
            try {
                var params = MethodType.fromMethodDescriptorString(descriptor, type.getClassLoader()).parameterArray();
                return type.getDeclaredMethod(method, params);
            } catch (ReflectiveOperationException e) {
                throw new IllegalArgumentException("无法装配指令 " + location(), e);
            }
        }
    }

    private BackendMethodRegister(Side side) {
        this.side = side;
        versions = new VersionManager<>(side.directory() + "/backend", classes);
    }

    static void onScan(ModFileScanData.AnnotationData data, Dist dist, String modId, String version) {
        var spec = data.annotationData();
        var key = (String) spec.get("key");
        var side = Side.valueOf(((ModAnnotation.EnumHolder) spec.get("side")).value());
        var entry = new VersionManager.Entry<>(version, modId, data.clazz().getClassName(), side);
        if (side != Side.CLIENT) SERVER.versions.register(key, entry);
        if (side != Side.SERVER) CLIENT.versions.register(key, entry);
    }

    static void onMembers(Class<? extends Annotation> annotation, Dist dist) {
        if (annotation != RegisterCommand.class) throw new IllegalArgumentException(annotation.getName());
        var scan = new MemberScan();
        CLIENT.commands.clear();
        SERVER.commands.clear();
        SERVER.collect(scan, CLIENT, true, dist == Dist.CLIENT);
        CLIENT.collect(scan, SERVER, dist == Dist.CLIENT, true);
    }

    private void collect(MemberScan scan, BackendMethodRegister peer, boolean local, boolean hasPeer) {
        classes.forEach((key, entry) -> {
            if (!local && entry.declaration() == Side.COMMON) return;
            var node = scan.read(entry.member());
            if (!scan.implementsType(node, BackendMethod.class))
                throw new IllegalArgumentException("后端必须实现 BackendMethod " + entry.member());
            for (MethodNode method : node.methods) {
                var spec = MemberScan.annotation(method, Type.getDescriptor(RegisterCommand.class));
                if (spec == null) continue;
                var caller = Side.valueOf(((String[]) attribute(spec, "side"))[1]);
                if (caller == Side.COMMON) throw new IllegalArgumentException("指令调用端须为 CLIENT 或 SERVER");
                if (entry.declaration() == Side.COMMON && caller != side || !local && caller == side) continue;
                var route = new Route(key, entry.implementationVersion(), (String) attribute(spec, "template"), caller, side);
                var declaration = new Declaration(route, entry.member(), method.name, method.desc, callerType(spec));
                var args = Type.getArgumentTypes(method.desc);
                if ((method.access & (Opcodes.ACC_STATIC | Opcodes.ACC_ABSTRACT)) != 0
                        || args.length < 1 || args.length > 2
                        || !args[args.length - 1].equals(Type.getType(DataObject.class))
                        || args.length == 2 && !args[0].equals(Type.getType(CommandFrame.class))
                        || !scan.subtype(Type.getReturnType(method.desc), CompletionStage.class))
                    throw new IllegalArgumentException("无效的异步指令签名 " + declaration.location());
                if (local) add(declaration);
                if (hasPeer && caller != side) peer.add(declaration);
            }
        });
    }

    // 代理端不加载执行类。ASM 不写出省略的注解默认值。
    private static Caller callerType(AnnotationNode spec) {
        for (int i = 0; i < spec.values.size(); i += 2)
            if ("caller".equals(spec.values.get(i))) return Caller.valueOf(((String[]) spec.values.get(i + 1))[1]);
        return Caller.BOTH;
    }

    private static Object attribute(AnnotationNode spec, String name) {
        for (int i = 0; i < spec.values.size(); i += 2)
            if (name.equals(spec.values.get(i))) return spec.values.get(i + 1);
        throw new IllegalArgumentException("指令缺少 " + name);
    }

    private void add(Declaration entry) {
        var old = commands.putIfAbsent(entry.route.path(), entry);
        if (old != null) throw new IllegalArgumentException(side + " 指令路径冲突 " + entry.route.template()
                + " / " + old.location() + " / " + entry.location());
    }

    /** 将选出的声明交给模块。注册桥不持有运行时的模块句柄或指令树。 */
    public static void install(Side side, BiConsumer<String, Class<? extends BackendMethod>> backend,
                               Consumer<Declaration> command) {
        var declarations = switch (side) {
            case CLIENT -> CLIENT;
            case SERVER -> SERVER;
            case COMMON -> throw new IllegalArgumentException("后端需要具体的逻辑端");
        };
        var loader = Thread.currentThread().getContextClassLoader();
        for (var entry : declarations.classes.entrySet()) {
            var name = entry.getValue().member();
            try {
                var type = Class.forName(name, false, loader).asSubclass(BackendMethod.class);
                backend.accept(entry.getKey(), type);
            } catch (ClassNotFoundException e) {
                throw new IllegalArgumentException("找不到后端类 " + name, e);
            }
        }
        declarations.commands.values().forEach(command);
    }
}

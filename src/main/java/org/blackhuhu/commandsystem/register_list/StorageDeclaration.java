package org.blackhuhu.commandsystem.register_list;

import com.google.common.reflect.TypeToken;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.Bake;
import org.blackhuhu.commandsystem.api.database.annotation.RegisterDataBridge;
import org.blackhuhu.commandsystem.api.database.annotation.RegisterDefaultFile;
import org.blackhuhu.commandsystem.api.database.cache.BakeFunction;
import org.blackhuhu.commandsystem.api.database.cache.BakePort;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.subsystem.file_save.Config;
import org.blackhuhu.commandsystem.api.subsystem.file_save.ConfigWriter;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.subsystem.file_save.defaults.BuildFiles;
import org.blackhuhu.commandsystem.util.MemberScan;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.infrastructure.RegistrationFactory;
import org.objectweb.asm.Type;

import java.lang.annotation.Annotation;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;

/** 只收集未绑定的方法。装配时向逻辑端交付只读声明，实例由本端管理。 */
public final class StorageDeclaration {
    static final List<Class<? extends Annotation>> ANNOTATIONS =
            List.of(Bake.class, RegisterDefaultFile.class, RegisterDataBridge.class);

    /** 两种桥都适配为接收者、账号表、参数和标记，便于运行时直接调用。 */
    public record Bridge(MethodHandle method, boolean needsDirtyMark) {}

    /** 注解入口在扫描时就固定相对路径。接口入口仍可在本端初始化后提供目标。 */
    public record Baking(MethodHandle method, Path product, FileCodecRegister.ProductCodecs codecs) {
        Baking(MethodHandle method, Path product) {
            this(method, product, product == null ? null : FileCodecRegister.productCodecs(product));
        }
    }

    private final Class<? extends DataStorage> type;
    private final Side side;
    private final Map<String, Baking> bakes = new LinkedHashMap<>();
    private final Map<String, MethodHandle> defaults = new LinkedHashMap<>();
    private final Map<String, Bridge> bridges = new LinkedHashMap<>();

    StorageDeclaration(Class<? extends DataStorage> type, Side side) {
        this.type = type;
        this.side = side;
        RegistrationFactory.factory(type); // 只校验构造器，首次调用才由 ModuleHandle 构造。
    }

    /** 手动登记已经确定具体类型，沿用自动注册的三类下属方法检查。 */
    public static StorageDeclaration scan(Class<? extends DataStorage> type, Side side) {
        var declaration = new StorageDeclaration(type, side);
        var scan = new MemberScan();
        for (var annotation : ANNOTATIONS) declaration.collect(scan, annotation);
        return declaration;
    }

    public Class<? extends DataStorage> type() { return type; }
    public Map<String, Baking> bakes() { return Collections.unmodifiableMap(bakes); }
    public Map<String, MethodHandle> defaults() { return Collections.unmodifiableMap(defaults); }
    public Map<String, Bridge> bridges() { return Collections.unmodifiableMap(bridges); }

    void collect(MemberScan scan, Class<? extends Annotation> annotation) {
        var node = scan.read(type.getName());
        for (var method : node.methods) {
            if (MemberScan.annotation(method, Type.getDescriptor(annotation)) == null) continue;
            var signature = MethodType.fromMethodDescriptorString(method.desc, type.getClassLoader());
            try {
                register(type.getDeclaredMethod(method.name, signature.parameterArray()), annotation);
            } catch (ReflectiveOperationException error) {
                throw new IllegalArgumentException("无法登记 " + type.getName() + "." + method.name + method.desc, error);
            }
        }
        if (annotation == Bake.class && BakeFunction.class.isAssignableFrom(type))
            bakes.computeIfAbsent("bake", name -> new Baking(interfaceMethod(BakeFunction.class, name, BakePort.class), null));
        else if (annotation == RegisterDefaultFile.class && Config.class.isAssignableFrom(type))
            defaults.computeIfAbsent("create", name -> interfaceMethod(Config.class, name, ConfigWriter.class));
    }

    /** 注解入口已经校验过签名。同名入口只登记一次，继承的接口实现按实际接收者分派。 */
    private static MethodHandle interfaceMethod(Class<?> contract, String name, Class<?> parameter) {
        try {
            return MethodHandles.lookup().findVirtual(contract, name, MethodType.methodType(void.class, parameter));
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("无法绑定模块接口 " + contract.getName() + "." + name, failure);
        }
    }

    private void register(Method method, Class<? extends Annotation> annotation) throws IllegalAccessException {
        if (method.isBridge() || method.isSynthetic() || Modifier.isStatic(method.getModifiers())
                || Modifier.isAbstract(method.getModifiers()) || method.getDeclaringClass() != type
                || ANNOTATIONS.stream().filter(method::isAnnotationPresent).count() != 1)
            throw new IllegalArgumentException("下属方法须为只标记一种用途的实例方法 " + method);

        var call = MethodHandles.privateLookupIn(type, MethodHandles.lookup()).unreflect(method);
        if (annotation == Bake.class) {
            if (!DataObject.class.isAssignableFrom(method.getReturnType()) || method.getParameterCount() != 1
                    || method.getParameterTypes()[0] != BakePort.class)
                throw new IllegalArgumentException("烘焙方法须接收 BakePort 并同步返回 DataObject " + method);
            var bake = method.getDeclaredAnnotation(Bake.class);
            String key = registrationKey(method, bake.value());
            if (key.equals("bake") && BakeFunction.class.isAssignableFrom(type))
                throw new IllegalArgumentException("烘焙键 bake 与 BakeFunction 接口冲突 " + method);
            String product = bake.product();
            if (!BuildFiles.bakeProduct(product, side))
                throw new IllegalArgumentException("无效的 " + side + " 烘焙成品路径 " + product + " / " + method);
            add(bakes, key, new Baking(call, Path.of(product)), method);
        } else if (annotation == RegisterDefaultFile.class) {
            checkVoid(method, ConfigWriter.class);
            add(defaults, method.getName(), call, method);
        } else {
            var params = method.getParameterTypes();
            if (!(Arrays.equals(params, new Class<?>[]{DataTable.class, DataObject.class})
                    || Arrays.equals(params, new Class<?>[]{DataTable.class, DataObject.class, DirtyMarkTransfer.class}))
                    || !CompletionStage.class.isAssignableFrom(method.getReturnType())
                    || !DataObject.class.isAssignableFrom(TypeToken.of(method.getGenericReturnType())
                            .resolveType(CompletionStage.class.getTypeParameters()[0]).getRawType()))
                throw new IllegalArgumentException("数据桥须接收 (DataTable, DataObject[, DirtyMarkTransfer])"
                        + " 并返回 CompletionStage<DataObject> " + method);
            var key = registrationKey(method, method.getDeclaredAnnotation(RegisterDataBridge.class).value());
            boolean marked = params.length == 3;
            if (!marked) call = MethodHandles.dropArguments(call, 3, DirtyMarkTransfer.class);
            add(bridges, key, new Bridge(call, marked), method);
        }
    }

    /** Bake.value 保留数组签名。烘焙和数据桥的每个方法都只登记一个键。 */
    private static String registrationKey(Method method, String... values) {
        if (values.length > 1) throw new IllegalArgumentException("一个下属方法只能指定一个注册键 " + method);
        if (values.length == 0 || values[0].isEmpty()) return method.getName();
        if (values[0].isBlank()) throw new IllegalArgumentException("下属方法注册键不能全为空白 " + method);
        return values[0];
    }

    private <T> void add(Map<String, T> target, String key, T value, Method method) {
        if (target.putIfAbsent(key, value) != null)
            throw new IllegalArgumentException("下属方法键冲突 " + type.getName() + " / " + key + " / " + method);
    }

    private static void checkVoid(Method method, Class<?> parameter) {
        if (method.getReturnType() != void.class || method.getParameterCount() != 1
                || method.getParameterTypes()[0] != parameter)
            throw new IllegalArgumentException("下属方法须返回 void 并只接收 " + parameter.getSimpleName() + " " + method);
    }
}

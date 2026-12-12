package org.blackhuhu.commandsystem.register_list;

import com.google.common.primitives.Primitives;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.AutoRegistry;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.lua.LuaApiHost;
import org.blackhuhu.commandsystem.api.backend.lua.LuaCallable;
import org.blackhuhu.commandsystem.api.backend.lua.LuaFunctionRegistry;
import org.blackhuhu.commandsystem.api.backend.lua.LuaFunctionRegistry.Context;
import org.blackhuhu.commandsystem.api.backend.lua.LuaFunctionRegistry.Handler;
import org.blackhuhu.commandsystem.api.backend.lua.LuaKernel;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaRef;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.auto_register.lua.CoreLuaHost;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.data_object.DataCodecRegistryImpl;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;
import org.blackhuhu.commandsystem.util.infrastructure.RegistrationFactory;
import org.blackhuhu.commandsystem.version.VersionManager;
import org.blackhuhu.commandsystem.version.VersionManager.Entry;
import org.squiddev.cobalt.Constants;
import org.squiddev.cobalt.LuaValue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.WildcardType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;

/** 扫描阶段只选择宿主声明。每个核心独立装配本端方法、宿主实例及工厂产物。 */
public final class LuaApiHostRegister implements AutoRegistry.VersionedRegistryHandler {
    public static final LuaApiHostRegister INSTANCE = new LuaApiHostRegister();

    private final Map<String, Entry<String>> hosts = new LinkedHashMap<>();
    private final VersionManager<String, String> versions = new VersionManager<>("lua/host", hosts);

    @Override
    public void register(ModFileScanData.AnnotationData data, Dist dist, String modId, String version) {
        if (dist != Dist.CLIENT && Boolean.TRUE.equals(data.annotationData().get("clientOnly"))) return;
        String type = data.clazz().getClassName();
        String key = (String) data.annotationData().getOrDefault("key", "");
        versions.register(key.isEmpty() ? type : key, new Entry<>(version, modId, type, type));
    }

    /** 独立 JVM 没有 FML 扫描结果，沿用游戏内的内置宿主声明。 */
    public static LuaApiHostRegister builtins() {
        var bridge = new LuaApiHostRegister();
        Class<?> host = CoreLuaHost.class;
        String key = host.getDeclaredAnnotation(LuaApiHost.class).key();
        bridge.versions.register(key.isEmpty() ? host.getName() : key,
                new Entry<>(host.getDeclaredAnnotation(Version.class).value(), Commandsystem.MODID, host.getName(), host.getName()));
        return bridge;
    }

    private record Path(String prefix, String name) {}

    /** 先整组替换同键宿主，再从不同宿主提供的同名方法中选出本端版本。 */
    public void install(LuaKernel kernel, DataCodecRegistry<LuaValue> codecs, LuaFunctionRegistry target) {
        Map<Path, Entry<Method>> selected = new LinkedHashMap<>();
        var methods = new VersionManager<>(kernel.side() + "/lua/functions", selected);
        List<Entry<String>> declarations;
        synchronized (hosts) {
            declarations = List.copyOf(hosts.values());
        }
        for (var host : declarations) {
            Class<?> type;
            try {
                type = Class.forName(host.member(), false, Thread.currentThread().getContextClassLoader());
            } catch (ClassNotFoundException error) {
                throw new IllegalArgumentException("找不到 Lua 宿主 " + host.member(), error);
            }
            LuaApiHost spec = type.getDeclaredAnnotation(LuaApiHost.class);
            if (spec == null) throw new IllegalArgumentException("缺少 Lua 宿主注解 " + type);
            for (Method method : type.getDeclaredMethods()) {
                LuaCallable call = method.getDeclaredAnnotation(LuaCallable.class);
                if (call == null || method.isBridge() || method.isSynthetic()) continue;
                if (call.runSide() != Side.COMMON && call.runSide() != kernel.side()) continue;
                if (Modifier.isStatic(method.getModifiers()) || !method.trySetAccessible()) {
                    throw new IllegalArgumentException("Lua 宿主方法必须为可访问的实例方法 " + method);
                }
                Path path = new Path(call.prefix().isEmpty() ? spec.prefix() : call.prefix(),
                        call.name().isEmpty() ? method.getName() : call.name());
                Entry<Method> previous = selected.get(path);
                if (previous != null && methods.compare(previous.implementationVersion(), host.implementationVersion()) == 0) {
                    throw new IllegalArgumentException("Lua 方法重名 " + previous.declaration() + " / " + method);
                }
                methods.register(path, new Entry<>(host.implementationVersion(), host.provider(), method.toString(), method));
            }
        }
        var instances = new HashMap<Class<?>, Object>();
        selected.forEach((path, entry) -> {
            Method method = entry.declaration();
            LuaCallable call = method.getDeclaredAnnotation(LuaCallable.class);
            Object host = instances.computeIfAbsent(method.getDeclaringClass(), type -> RegistrationFactory.factory(type).get());
            try {
                Handler handler = call.factory() ? factory(host, method, kernel) : adapt(host, method, call, codecs);
                target.register(path.prefix(), path.name(), call.runSide(), call.runThread(), handler);
            } catch (RuntimeException error) {
                throw new IllegalArgumentException("无法装配 Lua 方法 " + method, error);
            }
        });
    }

    private static Handler factory(Object host, Method method, LuaKernel kernel) {
        if (method.getReturnType() != Handler.class || !Arrays.equals(method.getParameterTypes(), new Class<?>[]{LuaKernel.class})) {
            throw new IllegalArgumentException("Lua 工厂签名应为 Handler method(LuaKernel)");
        }
        try {
            return Objects.requireNonNull((Handler) method.invoke(host, kernel), "Lua 工厂返回 null");
        } catch (ReflectiveOperationException error) {
            throw new IllegalArgumentException("调用 Lua 工厂失败 " + method, error.getCause() == null ? error : error.getCause());
        }
    }

    private static Handler adapt(Object host, Method method, LuaCallable call, DataCodecRegistry<LuaValue> codecs) {
        Type[] parameters = method.getGenericParameterTypes();
        int injected = 0;
        while (injected < parameters.length && (parameters[injected] == Context.class || parameters[injected] == LuaRef.class)) {
            if (parameters[injected] == LuaRef.class && call.runThread() != LuaCallable.RunThread.LUA) {
                throw new IllegalArgumentException("主线程不能注入 LuaRef");
            }
            if (injected > 1 || injected == 1 && parameters[0] == parameters[1]) {
                throw new IllegalArgumentException("重复注入上下文或 LuaRef");
            }
            injected++;
        }
        int offset = injected;
        var readers = Arrays.stream(parameters).skip(offset).map(type -> reader(type, codecs)).toList();
        boolean async = CompletionStage.class.isAssignableFrom(method.getReturnType());
        Type result = method.getGenericReturnType();
        if (async) {
            if (!(result instanceof ParameterizedType stage) || stage.getActualTypeArguments().length != 1) {
                throw new IllegalArgumentException("异步方法需要声明结果类型");
            }
            result = stage.getActualTypeArguments()[0];
        }
        boolean empty = result == void.class || result == Void.class;
        if (!empty) reader(result, codecs);
        DataValue nil = codecs.fromLua(DataTypes.NULL, Constants.NIL).orElseThrow();
        return (context, arguments) -> {
            if (arguments.size() != readers.size()) {
                throw new IllegalArgumentException(method.getName() + " 需要 " + readers.size() + " 个参数，收到 " + arguments.size());
            }
            Object[] input = new Object[parameters.length];
            for (int i = 0; i < offset; i++) {
                input[i] = parameters[i] == Context.class ? context
                        : context.ref().orElseThrow(() -> new IllegalStateException("当前调用没有本地 LuaRef"));
            }
            for (int i = 0; i < readers.size(); i++) input[i + offset] = readers.get(i).apply(arguments.get(i));
            try {
                Object value = method.invoke(host, input);
                CompletionStage<?> stage = async ? (CompletionStage<?>) Objects.requireNonNull(value, "异步方法返回 null")
                        : CompletableFuture.completedFuture(value);
                return stage.thenApply(item -> empty ? List.of() : List.of(item == null ? nil : codecs.fromJava(item)));
            } catch (InvocationTargetException error) {
                return CompletableFuture.failedFuture(error.getCause());
            } catch (IllegalAccessException error) {
                return CompletableFuture.failedFuture(error);
            }
        };
    }

    /** 按声明预先构造每个参数的读取器，确保泛型容器收到已转换的元素。 */
    private static Function<DataValue, Object> reader(Type type, DataCodecRegistry<LuaValue> codecs) {
        if (type == DataValue.class) return value -> value;
        if (type == Object.class) return value -> dynamic(value, codecs);
        if (type instanceof WildcardType wildcard && wildcard.getLowerBounds().length == 0) {
            return reader(wildcard.getUpperBounds()[0], codecs);
        }
        if (type == List.class || type == Map.class || type instanceof ParameterizedType) {
            Type container = type;
            Type element = Object.class;
            if (type instanceof ParameterizedType generic) {
                container = generic.getRawType();
                Type[] types = generic.getActualTypeArguments();
                if (container == Map.class && types[0] != String.class) throw new IllegalArgumentException("映射只支持字符串键");
                element = types[types.length - 1];
            }
            Function<DataValue, Object> read = reader(element, codecs);
            if (container == List.class) return value -> value.isNull() ? null : list(value, codecs, read);
            if (container == Map.class) return value -> value.isNull() ? null : map(value, codecs, read);
            throw new IllegalArgumentException("不支持的 Lua 容器 " + type);
        }
        if (!(type instanceof Class<?> raw)) throw new IllegalArgumentException("不支持的 Lua 类型 " + type);
        Class<?> boxed = Primitives.wrap(raw);
        boolean integral = boxed == Long.class || boxed == Integer.class || boxed == Byte.class || boxed == Short.class;
        boolean floating = boxed == Double.class || boxed == Float.class;
        Class<?> scalar = integral ? Long.class : floating ? Double.class : boxed;
        if (scalar != DataObject.class && (!(codecs instanceof DataCodecRegistryImpl index) || !index.supportsLuaBinding(scalar))) {
            throw new IllegalArgumentException("没有唯一的 Java 和 Lua 转换 " + type);
        }
        return value -> {
            if (value.isNull()) {
                if (raw.isPrimitive()) throw new IllegalArgumentException("基本类型不能接收 nil " + type);
                return null;
            }
            if (integral || floating) return number(codecs.toJava(value, Number.class), boxed, integral);
            return codecs.toJava(value, boxed);
        };
    }

    private static Object dynamic(DataValue value, DataCodecRegistry<LuaValue> codecs) {
        if (value.isNull()) return null;
        if (DataTypes.LIST.equals(value.type())) return list(value, codecs, item -> dynamic(item, codecs));
        if (DataTypes.OBJECT.equals(value.type())) return map(value, codecs, item -> dynamic(item, codecs));
        return codecs.toJava(value, Object.class);
    }

    private static List<?> list(DataValue value, DataCodecRegistry<LuaValue> codecs, Function<DataValue, Object> read) {
        // Lua 的 {} 没有列表/映射标记。只有签名明确要求列表时，才把空映射解释为空列表。
        if (DataTypes.OBJECT.equals(value.type()) && codecs.toJava(value, DataObject.class).values().isEmpty()) {
            return new ArrayList<>();
        }
        List<?> inputs = codecs.toJava(value, List.class);
        var result = new ArrayList<>(inputs.size());
        for (Object item : inputs) result.add(read.apply((DataValue) item));
        return result;
    }

    private static Map<String, ?> map(DataValue value, DataCodecRegistry<LuaValue> codecs, Function<DataValue, Object> read) {
        var result = new LinkedHashMap<String, Object>();
        codecs.toJava(value, DataObject.class).values().forEach((key, item) -> result.put(key, read.apply(item)));
        return result;
    }

    private static Object number(Number input, Class<?> target, boolean integral) {
        double decimal = input.doubleValue();
        if (integral) {
            if (!(input instanceof Long) && (decimal != Math.rint(decimal) || decimal < -0x1p63 || decimal >= 0x1p63)) {
                throw new IllegalArgumentException("无法精确转换为整数 " + input);
            }
            long value = input.longValue();
            if (target == Long.class) return value;
            if (target == Integer.class) return Math.toIntExact(value);
            if (target == Short.class && (short) value == value) return (short) value;
            if (target == Byte.class && (byte) value == value) return (byte) value;
            throw new IllegalArgumentException("整数越界 " + target + " / " + input);
        }
        if (target == Double.class) return decimal;
        float narrowed = (float) decimal;
        if (!Float.isFinite(narrowed) || narrowed == 0 && decimal != 0) throw new IllegalArgumentException("浮点数越界 " + input);
        return narrowed;
    }
}

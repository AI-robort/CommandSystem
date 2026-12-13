package org.blackhuhu.commandsystem.subsystem.backend.lua;

import com.google.common.reflect.TypeToken;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.sub_system.lua.LuaModule;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaRef;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaApiHost;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaCallable;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaFunctionContainer;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaFunctionRegistry;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.RunSide;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.RunThread;
import org.blackhuhu.commandsystem.register_list.LuaApiHostRegister.Host;
import org.blackhuhu.commandsystem.util.infrastructure.RegistrationFactory;
import org.blackhuhu.commandsystem.version.VersionManager;
import org.blackhuhu.commandsystem.version.VersionManager.Entry;
import org.squiddev.cobalt.Varargs;

import java.lang.reflect.GenericArrayType;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.WildcardType;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** 先合并同一宿主的单次和监听方法，再以完整函数路径选版。只有胜出入口才需要宿主实例。 */
final class LuaFunctionRegistryImpl implements LuaFunctionRegistry {
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z_0-9]*");
    private static final Set<String> KEYWORDS = Set.of("and", "break", "do", "else", "elseif", "end",
            "false", "for", "function", "goto", "if", "in", "local", "nil", "not", "or", "repeat",
            "return", "then", "true", "until", "while");
    private static final Set<String> RESERVED = Set.of("gui", "_G", "_ENV", "_VERSION", "assert", "error",
            "ipairs", "next", "pairs", "pcall", "select", "tonumber", "tostring", "type", "unpack", "xpcall",
            "rawequal", "rawget", "rawset", "rawlen", "setmetatable", "getmetatable", "string", "math",
            "table", "utf8", "coroutine", "package", "debug", "io", "os", "require", "load", "loadfile",
            "dofile", "loadstring", "getfenv", "setfenv", "collectgarbage", "print", "import");

    private final Map<String, LuaFunctionContainer> functions = new LinkedHashMap<>();

    LuaFunctionRegistryImpl(LuaModule module, List<Host> hosts) {
        RunSide side = Objects.requireNonNull(module.side());
        if (side == RunSide.BOTH) throw new IllegalArgumentException("需要具体的 Lua 运行端");
        var selected = new LinkedHashMap<Path, Entry<Methods>>();
        var versions = new VersionManager<>(side + "/lua/functions", selected);
        // 从高版本开始，同版本冲突只在实际胜出的版本上报错，和 FML 的遍历顺序无关。
        for (Host host : hosts.stream().sorted((a, b) -> versions.compare(b.version(), a.version())).toList()) {
            collect(host.type(), side).forEach((path, methods) -> {
                var previous = selected.get(path);
                if (previous != null && versions.compare(previous.implementationVersion(), host.version()) == 0) {
                    throw new IllegalArgumentException("Lua 函数版本冲突 " + path.prefix + "." + path.name
                            + " / " + previous.member() + " / " + host.type().getName());
                }
                versions.register(path, new Entry<>(host.version(), host.provider(), host.type().getName(), methods));
            });
        }
        var instances = new HashMap<Class<?>, Object>();
        selected.forEach((path, entry) -> {
            var methods = entry.declaration();
            Object instance = instances.computeIfAbsent(methods.host, type -> RegistrationFactory.factory(type).get());
            register(path.prefix, methods.bind(module, instance, path.name));
        });
    }

    private record Path(String prefix, String name) {}

    private record Signature(String name, List<Class<?>> parameters) {
        Signature(Method method) { this(method.getName(), List.of(method.getParameterTypes())); }
    }

    private static Map<Path, Methods> collect(Class<?> type, RunSide side) {
        var host = type.getDeclaredAnnotation(LuaApiHost.class);
        if (host == null) throw new IllegalArgumentException("缺少 Lua 宿主注解 " + type.getName());
        var inherited = new HashMap<Signature, Set<LuaCallable>>();
        for (Class<?> contract : TypeToken.of(type).getTypes().interfaces().rawTypes()) {
            for (var method : contract.getDeclaredMethods()) {
                var call = method.getDeclaredAnnotation(LuaCallable.class);
                if (call == null || method.isBridge() || method.isSynthetic()
                        || Modifier.isStatic(method.getModifiers()) || Modifier.isPrivate(method.getModifiers())) continue;
                inherited.computeIfAbsent(new Signature(method), ignored -> new HashSet<>()).add(call);
            }
        }
        var groups = new LinkedHashMap<Path, Methods>();
        var methods = new LinkedHashSet<>(Arrays.asList(type.getMethods()));
        Collections.addAll(methods, type.getDeclaredMethods());
        for (var method : methods) {
            if (method.isBridge() || method.isSynthetic()) continue;
            var call = annotation(method, inherited);
            if (call == null || call.runSide() != RunSide.BOTH && call.runSide() != side) continue;
            String prefix = call.prefix().isEmpty() ? host.prefix() : call.prefix();
            String name = call.name().isEmpty() ? method.getName() : call.name();
            checkPath(prefix, name);
            var path = new Path(prefix, name);
            groups.computeIfAbsent(path, ignored -> new Methods(type, call)).add(method, call);
        }
        return groups;
    }

    private static LuaCallable annotation(Method method, Map<Signature, Set<LuaCallable>> inherited) {
        var direct = method.getDeclaredAnnotation(LuaCallable.class);
        if (direct != null) return direct;
        var declarations = inherited.get(new Signature(method));
        if (declarations == null) return null;
        if (declarations.size() != 1) throw new IllegalArgumentException("Lua 接口方法声明不一致 " + method);
        return declarations.iterator().next();
    }

    private static final class Methods {
        final Class<?> host;
        final LuaCallable declaration;
        Method single;
        Method watch;

        Methods(Class<?> host, LuaCallable declaration) {
            this.host = host;
            this.declaration = declaration;
        }

        void add(Method method, LuaCallable call) {
            if (Modifier.isStatic(method.getModifiers()) || !method.trySetAccessible()) {
                throw new IllegalArgumentException("Lua 宿主方法必须为可访问的实例方法 " + method);
            }
            if (declaration.factory() != call.factory() || declaration.runSide() != call.runSide()
                    || declaration.runThread() != call.runThread()) {
                throw new IllegalArgumentException("同一 Lua 入口的工厂、端或线程声明不一致 " + method);
            }
            Class<?>[] parameters = method.getParameterTypes();
            if (call.factory()) {
                if (!LuaFunctionContainer.class.isAssignableFrom(method.getReturnType())
                        || parameters.length != 1 || parameters[0] != LuaModule.class) {
                    throw new IllegalArgumentException("Lua 工厂须接收 LuaModule 并返回 LuaFunctionContainer " + method);
                }
            } else {
                validateParameters(method, parameters, call.runThread());
            }
            boolean listening = parameters.length > 0 && parameters[parameters.length - 1] == DirtyMarkTransfer.class;
            if ((listening ? watch : single) != null) throw new IllegalArgumentException("Lua 方法重名 " + method);
            if (listening) watch = method;
            else single = method;
            if (single != null && watch != null) {
                Type[] watched = watch.getGenericParameterTypes();
                if (!Arrays.equals(single.getGenericParameterTypes(), Arrays.copyOf(watched, watched.length - 1))
                        || !single.getGenericReturnType().equals(watch.getGenericReturnType())) {
                    throw new IllegalArgumentException("Lua 监听方法只能追加一个脏标记 " + single + " / " + watch);
                }
            }
        }

        LuaFunctionContainer bind(LuaModule module, Object instance, String name) {
            if (!declaration.factory()) {
                return new LuaHostFunction(module, name, instance, single, watch,
                        declaration.runSide(), declaration.runThread());
            }
            try {
                var function = (LuaFunctionContainer) single.invoke(instance, module);
                if (function == null || !name.equals(function.name()) || declaration.runSide() != function.runSide()
                        || declaration.runThread() != function.runThread()) {
                    throw new IllegalArgumentException("Lua 工厂产物与声明不符 " + single);
                }
                return function;
            } catch (InvocationTargetException error) {
                throw new IllegalStateException("Lua 工厂调用失败 " + single, error.getCause());
            } catch (IllegalAccessException error) {
                throw new IllegalArgumentException("无法访问 Lua 工厂 " + single, error);
            }
        }
    }

    private static void validateParameters(Method method, Class<?>[] parameters, RunThread thread) {
        for (int i = 0; i < parameters.length; i++) {
            Class<?> type = parameters[i];
            if (type == Context.class && i != 0 || type == DirtyMarkTransfer.class && i != parameters.length - 1
                    || type == LuaRef.class && !(i == 0 || i == 1 && parameters[0] == Context.class)) {
                throw new IllegalArgumentException("Lua 宿主注入参数位置错误 " + method);
            }
        }
        if (thread == RunThread.MINECRAFT && (luaObject(method.getGenericReturnType())
                || Arrays.stream(method.getGenericParameterTypes()).anyMatch(LuaFunctionRegistryImpl::luaObject))) {
            throw new IllegalArgumentException("Minecraft 主线程不能接收或返回 Lua 对象 " + method);
        }
    }

    private static boolean luaObject(Type type) {
        if (type instanceof GenericArrayType array) return luaObject(array.getGenericComponentType());
        if (type instanceof WildcardType wildcard) {
            return Arrays.stream(wildcard.getUpperBounds()).anyMatch(LuaFunctionRegistryImpl::luaObject)
                    || Arrays.stream(wildcard.getLowerBounds()).anyMatch(LuaFunctionRegistryImpl::luaObject);
        }
        if (type instanceof ParameterizedType generic) {
            return luaObject(generic.getRawType())
                    || Arrays.stream(generic.getActualTypeArguments()).anyMatch(LuaFunctionRegistryImpl::luaObject);
        }
        return type instanceof Class<?> raw && (LuaRef.class.isAssignableFrom(raw) || Varargs.class.isAssignableFrom(raw)
                || raw.isArray() && luaObject(raw.componentType()));
    }

    static void checkPath(String prefix, String name) {
        if (!IDENTIFIER.matcher(prefix).matches() || KEYWORDS.contains(prefix) || RESERVED.contains(prefix)
                || !IDENTIFIER.matcher(name).matches() || KEYWORDS.contains(name)) {
            throw new IllegalArgumentException("无效或保留的 Lua 函数路径 " + prefix + "." + name);
        }
    }

    @Override public synchronized boolean hasPrefix(String prefix) {
        String start = Objects.requireNonNull(prefix) + ".";
        return functions.keySet().stream().anyMatch(key -> key.startsWith(start));
    }

    @Override public synchronized List<LuaFunctionContainer> byPrefix(String prefix) {
        String start = Objects.requireNonNull(prefix) + ".";
        return functions.entrySet().stream().filter(entry -> entry.getKey().startsWith(start))
                .map(Map.Entry::getValue).toList();
    }

    @Override public synchronized Map<String, LuaFunctionContainer> snapshot() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(functions));
    }

    @Override public synchronized void register(String prefix, LuaFunctionContainer function) {
        String name = function.name();
        checkPath(prefix, name);
        functions.put(prefix + "." + name, function);
    }
}

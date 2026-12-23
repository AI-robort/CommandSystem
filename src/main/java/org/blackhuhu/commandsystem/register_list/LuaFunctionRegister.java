package org.blackhuhu.commandsystem.register_list;

import com.google.common.reflect.TypeToken;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.modscan.ModAnnotation;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.LuaFunction;
import org.blackhuhu.commandsystem.api.subsystem.lua.RegisterLuaFunction;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.infrastructure.RegistrationFactory;
import org.blackhuhu.commandsystem.version.VersionManager;
import org.jetbrains.annotations.ApiStatus;

import java.lang.annotation.Annotation;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Type;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/** 第一阶段按端和类键选版，第二阶段只校验胜出类。发布的声明不持有运行实例。 */
@ApiStatus.Internal
public final class LuaFunctionRegister {
    private static final Type ARGUMENTS = new TypeToken<List<ValueContainer>>() {}.getType();
    private static volatile Map<Side, Map<String, Declaration>> published = Map.of();

    public record Declaration(Supplier<?> factory, MethodHandle method) {}

    private static final class Candidates {
        final Map<String, VersionManager.Entry<String>> types = new LinkedHashMap<>();
        final VersionManager<String, String> versions;

        Candidates(Side side) { versions = new VersionManager<>(side.directory() + "/lua/functions", types); }
    }

    private final Candidates client = new Candidates(Side.CLIENT);
    private final Candidates server = new Candidates(Side.SERVER);

    void scan(ModFileScanData.AnnotationData data, Dist dist, String modId, String version) {
        var spec = data.annotationData();
        String key = (String) spec.get("value");
        String name = data.clazz().getClassName();
        var side = spec.get("side") instanceof ModAnnotation.EnumHolder selected
                ? Side.valueOf(selected.value()) : Side.COMMON;
        var entry = new VersionManager.Entry<>(version, modId, name, name);
        if (side != Side.CLIENT) server.versions.register(key, entry);
        if (side != Side.SERVER && dist == Dist.CLIENT) client.versions.register(key, entry);
    }

    void collect(Class<? extends Annotation> annotation, Dist dist) throws ReflectiveOperationException {
        var selected = new EnumMap<Side, Map<String, Declaration>>(Side.class);
        selected.put(Side.SERVER, declarations(server, Side.SERVER));
        if (dist == Dist.CLIENT) selected.put(Side.CLIENT, declarations(client, Side.CLIENT));
        published = Map.copyOf(selected);
    }

    private static Map<String, Declaration> declarations(Candidates selected, Side side)
            throws ReflectiveOperationException {
        var result = new LinkedHashMap<String, Declaration>();
        for (var entry : selected.types.entrySet()) {
            String key = entry.getKey();
            var type = Class.forName(entry.getValue().member(), false, Thread.currentThread().getContextClassLoader());
            var factory = RegistrationFactory.factory(type);
            boolean declared = LuaFunction.class.isAssignableFrom(type);
            if (declared) {
                validate(type.getMethod("function", List.class));
                add(result, key, new Declaration(factory, null));
            }
            for (var method : type.getDeclaredMethods()) {
                if (method.isSynthetic() || method.isBridge()) continue;
                var marker = method.getDeclaredAnnotation(RegisterLuaFunction.class);
                if (marker == null) continue;
                declared = true;
                if (marker.side() != Side.COMMON && marker.side() != side) continue;
                validate(method);
                String name = marker.value().isEmpty() ? method.getName() : marker.value();
                if (name.isBlank() || !name.equals(name.strip())) throw new IllegalArgumentException("无效 Lua 方法名 " + method);
                var unbound = MethodHandles.privateLookupIn(type, MethodHandles.lookup()).unreflect(method);
                add(result, key + "." + name, new Declaration(factory, unbound));
            }
            if (!declared) throw new IllegalArgumentException("Lua 函数组没有声明函数 " + type.getName());
        }
        return Map.copyOf(result);
    }

    private static void validate(Method method) {
        if (Modifier.isStatic(method.getModifiers()) || Modifier.isAbstract(method.getModifiers())
                || method.getParameterCount() != 1 || !method.getGenericParameterTypes()[0].equals(ARGUMENTS)
                || !CompletionStage.class.isAssignableFrom(method.getReturnType())
                || !TypeToken.of(method.getGenericReturnType()).resolveType(CompletionStage.class.getTypeParameters()[0])
                        .getType().equals(ARGUMENTS))
            throw new IllegalArgumentException("Lua 函数须只接收 List<ValueContainer> 并异步返回同类列表 " + method);
    }

    private static void add(Map<String, Declaration> declarations, String key, Declaration declaration) {
        if (declarations.putIfAbsent(key, declaration) != null) throw new IllegalArgumentException("重复的 Lua 函数 " + key);
    }

    public static Map<String, Declaration> selected(Side side) {
        if (side == Side.COMMON) throw new IllegalArgumentException("Lua 函数需要具体逻辑端");
        return published.getOrDefault(side, Map.of());
    }
}

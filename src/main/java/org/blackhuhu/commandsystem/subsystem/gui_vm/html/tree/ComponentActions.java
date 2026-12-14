package org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree;

import org.blackhuhu.commandsystem.api.sub_system.html.file.component.Component;
import org.blackhuhu.commandsystem.api.sub_system.html.input.GuiAction;
import org.blackhuhu.commandsystem.api.sub_system.html.input.GuiActionHandler;
import org.blackhuhu.commandsystem.api.sub_system.html.input.GuiInputFrame;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.LinkedHashMap;
import java.util.Map;

/** 类型缓存只持有方法。每个实例单独绑定接收者。 */
final class ComponentActions {
    private static final ClassValue<Map<String, MethodHandle>> METHODS = new ClassValue<>() {
        @Override protected Map<String, MethodHandle> computeValue(Class<?> type) {
            Map<String, MethodHandle> result = new LinkedHashMap<>();
            for (Class<?> level = type; level != null; level = level.getSuperclass()) {
                for (Method method : level.getDeclaredMethods()) {
                    if (method.isAnnotationPresent(GuiAction.class) && !Modifier.isPublic(method.getModifiers())) {
                        throw new IllegalArgumentException("按键方法须为 public: " + method);
                    }
                }
            }
            for (Method method : type.getMethods()) {
                GuiAction action = method.getAnnotation(GuiAction.class);
                if (action == null || method.isBridge() || method.isSynthetic()) continue;
                String key = action.value();
                if (key.isBlank() || Modifier.isStatic(method.getModifiers()) || method.getReturnType() != boolean.class
                        || method.getParameterCount() != 1 || method.getParameterTypes()[0] != GuiInputFrame.class) {
                    throw new IllegalArgumentException("按键方法签名错误 " + key + ": " + method);
                }
                try {
                    MethodHandle handle;
                    try {
                        handle = MethodHandles.lookup().unreflect(method);
                    } catch (IllegalAccessException inaccessible) {
                        handle = MethodHandles.privateLookupIn(method.getDeclaringClass(), MethodHandles.lookup()).unreflect(method);
                    }
                    if (result.putIfAbsent(key, handle) != null) throw new IllegalArgumentException("重复按键行为 " + key + ": " + method);
                } catch (IllegalAccessException failure) {
                    throw new IllegalArgumentException("无法绑定按键行为 " + key + ": " + method, failure);
                }
            }
            return Map.copyOf(result);
        }
    };

    private ComponentActions() {}

    static Map<String, GuiActionHandler> bind(Component.Instance instance) {
        var methods = METHODS.get(instance.getClass());
        if (methods.isEmpty()) return Map.of();
        var result = new LinkedHashMap<String, GuiActionHandler>();
        methods.forEach((key, method) -> {
            MethodHandle bound = method.bindTo(instance);
            result.put(key, frame -> {
                try { return (boolean) bound.invokeExact(frame); }
                catch (RuntimeException | Error failure) { throw failure; }
                catch (Throwable failure) { throw new IllegalStateException("执行按键行为失败 " + key, failure); }
            });
        });
        return Map.copyOf(result);
    }
}

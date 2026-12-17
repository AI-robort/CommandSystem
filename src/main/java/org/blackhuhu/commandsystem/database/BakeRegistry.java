package org.blackhuhu.commandsystem.database;

import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.cache.Cache;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;

/** 二段扫描按逻辑端和胜出存储键登记烘焙方法。表中只保存声明，不持有账号、实例或缓存。 */
public final class BakeRegistry {
    private final Map<String, List<String>> methods = new LinkedHashMap<>();

    public void register(String key, List<String> names) {
        if (methods.putIfAbsent(key, List.copyOf(names)) != null)
            throw new IllegalArgumentException("烘焙方法重复登记 " + key);
    }

    /** 只解析此存储在第二阶段登记的方法，空清单也表示已经扫描过。 */
    List<Method> resolve(String key, Class<?> type) {
        var names = methods.get(key);
        if (names == null) throw new IllegalStateException("未登记烘焙清单 " + key);
        return names.stream().map(name -> {
            try {
                return checked(type.getDeclaredMethod(name, Cache.class));
            } catch (NoSuchMethodException missing) {
                throw new IllegalStateException("未找到已登记的烘焙方法 " + type.getName() + "." + name, missing);
            }
        }).toList();
    }

    /** 手工登记的存储没有自动扫描阶段，首次使用时独立解析。 */
    static List<Method> manual(Class<?> type) {
        return Arrays.stream(type.getDeclaredMethods())
                .filter(m -> !m.isSynthetic() && !m.isBridge() && m.isAnnotationPresent(Bake.class))
                .map(BakeRegistry::checked).toList();
    }

    private static Method checked(Method method) {
        if (!method.isAnnotationPresent(Bake.class) || method.isAnnotationPresent(DataGetter.class)
                || Modifier.isStatic(method.getModifiers()) || method.isBridge() || method.isSynthetic()
                || method.getParameterCount() != 1 || method.getParameterTypes()[0] != Cache.class
                || !(method.getGenericReturnType() instanceof ParameterizedType result)
                || result.getRawType() != CompletionStage.class || result.getActualTypeArguments()[0] != Void.class
                || !method.trySetAccessible()) {
            throw new IllegalArgumentException("无效的烘焙方法 " + method);
        }
        return method;
    }
}

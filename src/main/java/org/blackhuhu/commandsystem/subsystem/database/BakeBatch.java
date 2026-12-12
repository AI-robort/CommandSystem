package org.blackhuhu.commandsystem.subsystem.database;

import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.subsystem.database.cache.CacheImpl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/** 仅解析已按需加载的存储类。反射信息可复用，每轮进度属于一个实例。 */
final class BakeBatch {
    private static final Logger LOGGER = LoggerFactory.getLogger(BakeBatch.class);
    private static final ClassValue<List<Method>> METHODS = new ClassValue<>() {
        @Override
        protected List<Method> computeValue(Class<?> type) {
            return Arrays.stream(type.getDeclaredMethods())
                    .filter(m -> !m.isSynthetic() && m.isAnnotationPresent(Bake.class))
                    .map(BakeBatch::checked).toList();
        }
    };

    private static Method checked(Method method) {
        if (Modifier.isStatic(method.getModifiers()) || method.isAnnotationPresent(DataGetter.class)
                || method.getParameterCount() != 1 || method.getParameterTypes()[0] != Cache.class
                || !(method.getGenericReturnType() instanceof ParameterizedType result)
                || result.getRawType() != CompletionStage.class || result.getActualTypeArguments()[0] != Void.class
                || !method.trySetAccessible()) {
            throw new IllegalArgumentException("无效的烘焙方法 " + method);
        }
        return method;
    }

    private final List<Method> methods;
    private final BooleanSupplier valid;
    private final AtomicInteger completed = new AtomicInteger();
    private volatile boolean computing;

    BakeBatch(Class<?> type, BooleanSupplier valid) {
        methods = METHODS.get(type);
        this.valid = valid;
    }

    boolean running() {
        return completed.get() < methods.size() && valid.getAsBoolean();
    }

    Optional<Bake.Progress> progress() {
        int count = completed.get();
        return computing && count < methods.size() && valid.getAsBoolean()
                ? Optional.of(new Bake.Progress(count, methods.size())) : Optional.empty();
    }

    CompletionStage<Void> start(String key, Module instance, CacheImpl cache) {
        Cache observed = cache.observed(() -> computing = true, valid);
        CompletableFuture<?>[] tasks = new CompletableFuture<?>[methods.size()];
        for (int i = 0; i < tasks.length; ++i) {
            Method method = methods.get(i);
            var task = new CompletableFuture<Void>();
            tasks[i] = task.whenComplete((ignored, failure) -> {
                completed.incrementAndGet();
                if (failure != null && valid.getAsBoolean()) {
                    LOGGER.warn("数据库烘焙失败 {} / {}", key, method.getName(), failure);
                }
            });
            Thread.ofVirtual().name("database-bake-" + key).start(() -> {
                try {
                    if (!valid.getAsBoolean()) throw new IllegalStateException("烘焙绑定已失效");
                    var stage = (CompletionStage<?>) method.invoke(instance, observed);
                    stage.whenComplete((value, failure) -> {
                        if (failure == null) task.complete(null);
                        else task.completeExceptionally(failure);
                    });
                } catch (InvocationTargetException failure) {
                    task.completeExceptionally(failure.getCause());
                } catch (Throwable failure) {
                    task.completeExceptionally(failure);
                }
            });
        }
        return CompletableFuture.allOf(tasks);
    }
}

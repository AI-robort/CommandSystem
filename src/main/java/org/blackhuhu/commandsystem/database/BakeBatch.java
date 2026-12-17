package org.blackhuhu.commandsystem.database;

import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.database.cache.BakeMonitor;
import org.blackhuhu.commandsystem.database.cache.CacheImpl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;

/** 只执行烘焙注册表提供的方法，每轮进度归属于一个已初始化的存储实例。 */
final class BakeBatch {
    private static final Logger LOGGER = LoggerFactory.getLogger(BakeBatch.class);
    private final List<Method> methods;
    private final BooleanSupplier valid;
    private final BakeMonitor.Batch progress;

    BakeBatch(String key, CacheImpl cache, List<Method> methods, BooleanSupplier valid) {
        this.methods = methods;
        this.valid = valid;
        progress = cache.monitor().batch(key, methods.size(), valid);
    }

    boolean running() { return progress.running(); }

    Optional<Bake.Progress> progress() { return progress.progress(); }

    CompletionStage<Void> start(String key, Module instance, CacheImpl cache) {
        Cache observed = cache.forBatch(progress, valid);
        CompletableFuture<?>[] tasks = new CompletableFuture<?>[methods.size()];
        for (int i = 0; i < methods.size(); ++i) {
            Method method = methods.get(i);
            var task = new CompletableFuture<Void>();
            tasks[i] = task.whenComplete((ignored, failure) -> {
                progress.complete();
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

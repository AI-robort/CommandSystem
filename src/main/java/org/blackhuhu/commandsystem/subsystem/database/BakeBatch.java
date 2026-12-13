package org.blackhuhu.commandsystem.subsystem.database;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.subsystem.database.cache.CacheImpl;
import org.blackhuhu.commandsystem.subsystem.database.file_source.RootFiles;
import org.blackhuhu.commandsystem.subsystem.database.file_source.RootModule;
import org.blackhuhu.commandsystem.subsystem.database.path.PathTree;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.BiFunction;

/** 仅解析已按需加载的存储类。反射信息可复用，每轮进度属于一个实例。 */
final class BakeBatch {
    private static final Logger LOGGER = LoggerFactory.getLogger(BakeBatch.class);
    private static final ClassValue<List<Method>> METHODS = new ClassValue<>() {
        @Override
        protected List<Method> computeValue(Class<?> type) {
            return Arrays.stream(type.getDeclaredMethods())
                    .filter(m -> !m.isSynthetic() && m.isAnnotationPresent(Bake.class))
                    .filter(m -> !m.isAnnotationPresent(DataGetter.class))
                    .map(BakeBatch::checked).toList();
        }
    };

    private static Method checked(Method method) {
        if (Modifier.isStatic(method.getModifiers())
                || method.getParameterCount() != 1 || method.getParameterTypes()[0] != Cache.class
                || !(method.getGenericReturnType() instanceof ParameterizedType result)
                || result.getRawType() != CompletionStage.class || result.getActualTypeArguments()[0] != Void.class
                || !method.trySetAccessible()) {
            throw new IllegalArgumentException("无效的烘焙方法 " + method);
        }
        return method;
    }

    private final List<Method> methods;
    private final Map<FileProcessor, Cache.Baker<FileSource.Snapshot, DataObject>> bakers = new HashMap<>();
    private final PathTree<DatabaseRegistryImpl.Getter> tree;
    private final boolean preload;
    private final BooleanSupplier valid;
    private final AtomicInteger completed = new AtomicInteger();
    private volatile int total;
    private volatile boolean computing;

    BakeBatch(Module instance, DataObject initial, PathTree<DatabaseRegistryImpl.Getter> tree, BooleanSupplier valid,
              BiFunction<FileProcessor, FileSource.Snapshot, DataObject> process, boolean firstLoad) {
        methods = firstLoad ? METHODS.get(instance.getClass()) : List.of();
        this.tree = tree;
        this.valid = valid;
        for (var getter : tree.values()) {
            FileProcessor processor = getter.processor();
            if (processor == null || !processor.bake()) continue;
            bakers.put(processor, processor.bind(file -> process.apply(processor, file), initial, () -> computing = true));
        }
        preload = firstLoad && instance instanceof FileSource.Indexed && bakers.keySet().stream().anyMatch(FileProcessor::preload);
        total = methods.size() + (preload ? 1 : 0);
    }

    Cache.Baker<FileSource.Snapshot, DataObject> baker(FileProcessor processor) {
        return Objects.requireNonNull(bakers.get(processor), "文件烘焙器未绑定");
    }

    boolean running() {
        return completed.get() < total && valid.getAsBoolean();
    }

    Optional<Bake.Progress> progress() {
        int count = completed.get();
        int size = total;
        return computing && count < size && valid.getAsBoolean()
                ? Optional.of(new Bake.Progress(count, size)) : Optional.empty();
    }

    CompletionStage<Void> start(String key, Module instance, CacheImpl cache, RootFiles selected) {
        Cache observed = cache.observed(() -> computing = true, valid);
        CompletableFuture<?>[] tasks = new CompletableFuture<?>[total];
        for (int i = 0; i < methods.size(); ++i) {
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
        if (preload) {
            FileSource.Indexed source = instance instanceof RootModule module
                    ? module.bound(selected) : (FileSource.Indexed) instance;
            tasks[methods.size()] = CompletableFuture.runAsync(
                    () -> warmFiles(key, source),
                    task -> Thread.ofVirtual().name("database-preload-" + key).start(task));
        }
        return CompletableFuture.allOf(tasks);
    }

    private record Job(FileProcessor processor, String path) {}

    /** 先按完整读取规则选中唯一终点，再检查该方法是否预热。逐个提交，避免占满缓存队列。 */
    private void warmFiles(String key, FileSource.Indexed source) {
        var jobs = new ArrayList<Job>();
        var seen = new HashSet<String>();
        try {
            if (!valid.getAsBoolean()) return;
            var paths = source instanceof RootModule module ? module.fileKeys(tree::children) : source.fileKeys();
            for (String path : paths) {
                if (!valid.getAsBoolean()) return;
                if (!seen.add(path)) continue;
                var match = tree.find(path);
                if (match == null) continue;
                FileProcessor processor = match.value().processor();
                if (processor != null && processor.preload()) jobs.add(new Job(processor, path));
            }
        } catch (RuntimeException failure) {
            if (valid.getAsBoolean()) LOGGER.warn("枚举预热文件失败 {}", key, failure);
            jobs.clear();
        } finally {
            total = methods.size() + jobs.size();
        }
        for (Job job : jobs) {
            if (!valid.getAsBoolean()) return;
            try {
                source.bakeFile(job.path, baker(job.processor), null).toCompletableFuture().join();
            } catch (RuntimeException failure) {
                if (valid.getAsBoolean()) LOGGER.warn("预热失败 {} / {}", job.processor.key(), job.path, failure);
            } finally {
                completed.incrementAndGet();
            }
        }
    }
}

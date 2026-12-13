package org.blackhuhu.commandsystem.subsystem.database;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.subsystem.database.cache.CacheImpl;
import org.blackhuhu.commandsystem.subsystem.database.file_source.RootFiles;
import org.blackhuhu.commandsystem.subsystem.database.file_source.RootModule;
import org.blackhuhu.commandsystem.subsystem.database.path.PathTree;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;

/** 一份存储的句柄和持续监听。查询以参数内容区分，快照的修订号不参与去重。 */
final class StorageSlot {
    private record Query(String key, Map<String, DataValue> args) {}

    private static final class Watch {
        final DirtyMarkTransfer.Link link;
        int pending;
        boolean active;

        Watch(DirtyMarkTransfer target, BooleanSupplier valid) {
            link = new DirtyMarkTransfer.Link(target, valid);
        }
    }

    final ModuleHandle<?> handle;
    private final String key;
    private final FileSubscriptions files;
    private final PathTree<DatabaseRegistryImpl.Getter> tree;
    private final Supplier<RootFiles> root;
    private final Supplier<DataObject> initial;
    private volatile BakeBatch batch;
    private final Map<DirtyMarkTransfer, Map<Query, Watch>> watches = new WeakHashMap<>();
    private volatile Module loaded;
    private volatile boolean closing;

    StorageSlot(String key, ModuleHandle<?> handle, FileSubscriptions files,
                PathTree<DatabaseRegistryImpl.Getter> tree, Supplier<DataObject> initial, Supplier<RootFiles> root) {
        this.key = key;
        this.handle = handle;
        this.files = files;
        this.tree = tree;
        this.root = root;
        this.initial = initial;
    }

    Cache.Baker<FileSource.Snapshot, DataObject> baker(FileProcessor processor) {
        return batch.baker(processor);
    }

    Module get(CacheImpl cache, BooleanSupplier valid) {
        // 仅取得同步初始化后的实例。烘焙有独立的占用，不在此等待它。
        try {
            return invoke(cache, valid, CompletableFuture::completedFuture).toCompletableFuture().join();
        } catch (CompletionException failure) {
            if (failure.getCause() instanceof RuntimeException cause) throw cause;
            throw failure;
        }
    }

    Optional<Bake.Progress> progress(CacheImpl cache) {
        BakeBatch current = batch;
        if (current == null) return Optional.empty();
        return current.running() ? current.progress() : cache.progress(key);
    }

    /** 持有首次调用的句柄直至整组烘焙取得自己的占用，避免释放插入两者之间。 */
    private void ready(Module instance, CacheImpl cache, BooleanSupplier valid) {
        if (loaded == instance) return;
        BakeBatch first;
        RootFiles selected;
        synchronized (handle) {
            if (loaded == instance) return;
            // 主表的声明实例没有文件权限。给本轮预热固定一个根，避免换包后继续扫描新目录。
            selected = instance instanceof RootModule ? root.get() : null;
            first = new BakeBatch(instance, initial.get(), tree, () -> !cache.isClosed() && valid.getAsBoolean()
                    && (selected == null || selected.live()));
            batch = first;
            loaded = instance;
        }
        if (first.running()) {
            handle.invoke(module -> first.start(key, module, cache, selected))
                    .whenComplete((ignored, failure) -> { if (closing) release(); });
        }
    }

    <T> CompletionStage<T> invoke(CacheImpl cache, BooleanSupplier valid,
                                  Function<Module, CompletionStage<T>> operation) {
        check(valid);
        if (closing) throw new IllegalStateException("存储已关闭");
        var result = handle.invoke(module -> {
            check(valid);
            ready(module, cache, valid);
            return operation.apply(module);
        });
        result.whenComplete((ignored, failure) -> { if (closing) release(); });
        return result;
    }

    CompletionStage<DataObject> read(String key, DataObject args, DirtyMarkTransfer target,
                                    DataGetter.Watch<Module, CompletionStage<DataObject>> getter,
                                    CacheImpl cache, BooleanSupplier valid) {
        return invoke(cache, valid, module -> {
            if (target == null) return getter.read(module, args, null).thenApply(data -> checked(data, valid));

            Query query = new Query(key, args.values());
            Watch watch = begin(target, query, valid);
            var reference = new WeakReference<>(target);
            try {
                return getter.read(module, args, watch.link.source())
                        .thenApply(data -> checked(data, valid))
                        .whenComplete((data, failure) -> finish(reference.get(), query, watch, failure == null));
            } catch (RuntimeException | Error failure) {
                finish(target, query, watch, false);
                throw failure;
            }
        });
    }

    private static void check(BooleanSupplier valid) {
        if (!valid.getAsBoolean()) throw new SecurityException("读取绑定已失效");
    }

    private static DataObject checked(DataObject data, BooleanSupplier valid) {
        check(valid);
        return Objects.requireNonNull(data, "读取方法返回了空引用");
    }

    private synchronized Watch begin(DirtyMarkTransfer target, Query query, BooleanSupplier valid) {
        var group = watches.computeIfAbsent(target, ignored -> new HashMap<>());
        Watch watch = group.get(query);
        if (watch == null || !watch.link.live()) {
            watch = new Watch(target, valid);
            group.put(query, watch);
        }
        watch.pending++;
        return watch;
    }

    private synchronized void finish(DirtyMarkTransfer target, Query query, Watch watch, boolean success) {
        watch.pending--;
        if (success && !watch.active) {
            watch.active = true;
            watch.link.activate();
        }
        if (watch.pending == 0 && !watch.active) {
            var group = watches.get(target);
            if (group != null) {
                group.remove(query, watch);
                if (group.isEmpty()) watches.remove(target);
            }
        }
    }

    private synchronized boolean listening() {
        watches.values().removeIf(group -> {
            group.values().removeIf(watch -> !watch.link.live());
            return group.isEmpty();
        });
        return watches.keySet().iterator().hasNext();
    }

    boolean release() {
        synchronized (handle) {
            if (!closing && (listening() || files.listening(key))) return false;
            if (!handle.release()) return false;
            loaded = null;
            batch = null;
            return true;
        }
    }

    void save() {
        synchronized (handle) {
            if (loaded != null) loaded.saveOnRelease();
        }
    }

    void close() {
        closing = true;
        synchronized (this) {
            watches.clear();
        }
        release();
    }
}

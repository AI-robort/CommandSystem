package org.blackhuhu.commandsystem.database;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.bridge.DataHandle;
import org.blackhuhu.commandsystem.api.data.ValueContainer;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.database.cache.CacheImpl;
import org.blackhuhu.commandsystem.module.ModuleChain;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;

/** 一份存储的句柄和持续监听。查询以参数内容区分，快照的修订号不参与去重。 */
final class StorageSlot extends ModuleChain {
    private record Query(String key, Map<String, ValueContainer> args) {}

    private static final class Watch {
        final DirtyMarkTransfer.Link link;
        int pending;
        boolean active;

        Watch(DirtyMarkTransfer target, BooleanSupplier valid) {
            link = new DirtyMarkTransfer.Link(target, valid);
        }
    }

    private final String key;
    private final Supplier<List<Method>> bakes;
    private volatile BakeBatch batch;
    private final Map<DirtyMarkTransfer, Map<Query, Watch>> watches = new WeakHashMap<>();
    private volatile Module loaded;
    private final Set<DataHandle> handles = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

    boolean loaded(Module instance) { return loaded == instance; }

    synchronized void track(DataHandle handle, Module owner) {
        if (loaded != owner) {
            handle.close();
            throw new IllegalStateException("签发期间存储已释放");
        }
        handles.add(handle);
    }

    synchronized void closeHandles() {
        handles.forEach(DataHandle::close);
        handles.clear();
    }

    StorageSlot(String key, ModuleHandle<?> handle, Supplier<List<Method>> bakes) {
        super(null, handle);
        this.key = key;
        this.bakes = bakes;
    }

    void init(DataObject data) {
        synchronized (treeLock) {
            initialize(data);
        }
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
        synchronized (treeLock) {
            if (loaded == instance) return;
            first = new BakeBatch(key, cache, bakes.get(), () -> !cache.isClosed() && valid.getAsBoolean());
            batch = first;
            loaded = instance;
        }
        if (first.running()) invokeChain(module -> first.start(key, module, cache));
    }

    private <T> CompletionStage<T> invoke(CacheImpl cache, BooleanSupplier valid,
                                  Function<Module, CompletionStage<T>> operation) {
        check(valid);
        return invokeChain(module -> {
            check(valid);
            ready(module, cache, valid);
            return operation.apply(module);
        });
    }

    CompletionStage<DataObject> read(String key, DataObject args, DirtyMarkTransfer target,
                                    DataGetter.Watch<Module, CompletionStage<DataObject>> getter,
                                    CacheImpl cache, BooleanSupplier valid) {
        return invoke(cache, valid, module -> {
            if (target == null) return getter.read(module, args, null).thenApply(data -> checked(data, valid));

            Query query = new Query(key, org.blackhuhu.commandsystem.util.data_object.DataObject.copyOf(args).values());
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

    private void finish(DirtyMarkTransfer target, Query query, Watch watch, boolean success) {
        synchronized (this) {
            watch.pending--;
            if (watch.active) return;
            if (!success) {
                if (watch.pending > 0) return;
                var group = watches.get(target);
                if (group != null) {
                    group.remove(query, watch);
                    if (group.isEmpty()) watches.remove(target);
                }
                return;
            }
            watch.active = true;
        }
        // 首次读取期间可能已发生变化，激活时会同步补发通知。
        watch.link.activate();
    }

    private synchronized boolean listening() {
        watches.values().removeIf(group -> {
            group.values().removeIf(watch -> !watch.link.live());
            return group.isEmpty();
        });
        return watches.keySet().iterator().hasNext();
    }

    @Override protected boolean inUse() { return listening(); }

    @Override protected void released() {
        loaded = null;
        closeHandles();
        batch = null;
        synchronized (this) { watches.clear(); }
    }

    void save() {
        synchronized (treeLock) {
            if (loaded != null) loaded.saveOnRelease();
        }
    }
}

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
import org.blackhuhu.commandsystem.subsystem.module.ModuleChain;

import java.lang.ref.WeakReference;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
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
    private record Query(String key, Map<String, DataValue> args) {}

    private static final class Watch {
        final DirtyMarkTransfer.Link link;
        int pending;
        boolean active;

        Watch(DirtyMarkTransfer target, BooleanSupplier valid) {
            link = new DirtyMarkTransfer.Link(target, valid);
        }
    }

    private final FileMethods methods;
    private final Map<String, StorageSlot> children = new HashMap<>();
    private volatile RootFiles generation;
    private final String key;
    private final FileSubscriptions files;
    private final PathTree<DatabaseRegistryImpl.Getter> tree;
    private final Supplier<RootFiles> root;
    private final Supplier<DataObject> initial;
    private volatile BakeBatch batch;
    private final Map<DirtyMarkTransfer, Map<Query, Watch>> watches = new WeakHashMap<>();
    private volatile Module loaded;

    StorageSlot(String key, ModuleHandle<?> handle, FileSubscriptions files,
                PathTree<DatabaseRegistryImpl.Getter> tree, Supplier<DataObject> initial, Supplier<RootFiles> root,
                FileMethods methods) {
        super(null, handle);
        this.key = key;
        this.methods = methods;
        this.files = files;
        this.tree = tree;
        this.root = root;
        this.initial = initial;
    }

    private StorageSlot(StorageSlot parent, String name, RootFiles selected) {
        super(parent, new ModuleHandle<>(parent.methods.type(name)));
        key = name;
        files = null;
        methods = null;
        tree = new PathTree<>();
        root = () -> selected;
        initial = parent.initial;
        DataObject data = initial.get();
        if (data != null) initialize(data);
    }

    void init(DataObject data) {
        synchronized (treeLock) {
            initialize(data);
            children.values().forEach(child -> child.init(data));
        }
    }

    private StorageSlot child(String name, RootFiles selected) {
        synchronized (treeLock) {
            if (generation != selected || !selected.live()) throw new SecurityException("文件根已切换");
            if (!selected.available()) throw new IllegalStateException("当前没有选中的控制包");
            return children.computeIfAbsent(name, key -> new StorageSlot(this, key, selected));
        }
    }

    /** 视图只捕获调用方的授权，不持有独立的子表。旧账号视图不能查到新账号的子项。 */
    RootModule.Children view(Supplier<RootFiles> selected, Supplier<CacheImpl> cache) {
        return new RootModule.Children() {
            @Override public boolean has(String name, Class<?> type, Class<?>... required) {
                selected.get();
                if (name.isBlank()) throw new IllegalArgumentException("子模块键不能为空");
                var actual = methods == null ? null : methods.type(name);
                boolean matches = DatabaseRegistryImpl.matches(actual, type);
                for (var other : required) matches &= DatabaseRegistryImpl.matches(actual, other);
                return matches;
            }

            @Override public <T> Optional<T> get(String name, Class<T> type, Class<?>... required) {
                if (!has(name, type, required)) return Optional.empty();
                var current = selected.get();
                BooleanSupplier valid = () -> current.live() && current == selected.get();
                CacheImpl scope = cache.get();
                try {
                    Module result = invoke(scope, valid, parent -> child(name, current)
                            .invoke(scope, valid, CompletableFuture::completedFuture)).toCompletableFuture().join();
                    check(valid);
                    return Optional.of(type.cast(result));
                } catch (CompletionException failure) {
                    throw new IllegalStateException("子模块加载失败 " + key + "/" + name, failure.getCause());
                }
            }

            @Override public boolean release(String name) {
                if (name.isBlank()) throw new IllegalArgumentException("子模块键不能为空");
                var current = selected.get();
                synchronized (treeLock) {
                    StorageSlot child = children.get(name);
                    return current == generation && current.live() && child != null && child.release();
                }
            }
        };
    }

    Cache.Baker<FileSource.Snapshot, DataObject> baker(FileProcessor processor, RootFiles selected) {
        synchronized (treeLock) {
            if (methods != null && generation != selected) throw new SecurityException("烘焙根已切换");
            return batch.baker(processor);
        }
    }

    /** 原文交付或缓存未命中后才需要子实例，登记烘焙器本身不触发子模块加载。 */
    DataObject process(FileProcessor processor, Module instance, CacheImpl cache, RootFiles selected,
                       FileSource.Snapshot file) {
        String owner = methods == null ? null : methods.owner(processor.key());
        if (owner == null) return processor.process(instance, file);
        return child(owner, selected).invoke(cache, selected::live, module ->
                CompletableFuture.completedFuture(processor.process(module, file))).toCompletableFuture().join();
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
        if (loaded == instance && (methods == null || generation == root.get())) return;
        BakeBatch first;
        RootFiles selected;
        Set<DirtyMarkTransfer> retired;
        synchronized (treeLock) {
            boolean firstLoad = loaded != instance;
            if (!firstLoad && (methods == null || generation == root.get())) return;
            // 主表的声明实例没有文件权限。给本轮预热固定一个根，避免换包后继续扫描新目录。
            selected = methods != null || instance instanceof RootModule ? root.get() : null;
            retired = generation != selected ? discardChildren() : Set.of();
            generation = selected;
            first = new BakeBatch(key, cache, instance, initial.get(), tree, () -> !cache.isClosed() && valid.getAsBoolean()
                    && (selected == null || selected.live()),
                    (processor, file) -> process(processor, instance, cache, selected, file), firstLoad);
            batch = first;
            loaded = instance;
        }
        retired.forEach(DirtyMarkTransfer::markDirty);
        if (first.running()) {
            invokeChain(module -> first.start(key, module, cache, selected));
        }
    }

    <T> CompletionStage<T> invoke(CacheImpl cache, BooleanSupplier valid,
                                  Function<Module, CompletionStage<T>> operation) {
        check(valid);
        return invokeChain(module -> {
            check(valid);
            ready(module, cache, valid);
            return operation.apply(module);
        });
    }

    CompletionStage<DataObject> read(String key, DataObject args, DirtyMarkTransfer target,
                                    DatabaseRegistryImpl.Getter getter, CacheImpl cache, BooleanSupplier valid) {
        String owner = methods == null ? null : methods.owner(getter.key());
        if (owner == null) return readLocal(key, args, target, getter.call(), cache, valid);
        RootFiles selected = root.get();
        BooleanSupplier current = () -> valid.getAsBoolean() && selected.live();
        return invoke(cache, current, parent -> child(owner, selected)
                .readLocal(key, args, target, getter.call(), cache, current));
    }

    private CompletionStage<DataObject> readLocal(String key, DataObject args, DirtyMarkTransfer target,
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

    @Override protected Collection<StorageSlot> children() { return children.values(); }

    @Override protected boolean inUse() {
        return listening() || (files != null && files.listening(key));
    }

    @Override protected void released() {
        loaded = null;
        batch = null;
        generation = null;
        children.clear();
        synchronized (this) { watches.clear(); }
    }

    void save() {
        synchronized (treeLock) {
            children.values().forEach(StorageSlot::save);
            if (loaded != null) loaded.saveOnRelease();
        }
    }

    void rootChanged() {
        Set<DirtyMarkTransfer> retired;
        synchronized (treeLock) {
            if (generation == null || generation.live()) return;
            retired = discardChildren();
        }
        retired.forEach(DirtyMarkTransfer::markDirty);
    }

    /** 先完整移除旧子项，再在树锁外通知，避免回调重新登记到已失效的树。 */
    private Set<DirtyMarkTransfer> discardChildren() {
        if (children.isEmpty()) return Set.of();
        Set<DirtyMarkTransfer> retired = new HashSet<>();
        for (StorageSlot child : children.values()) {
            child.invalidateWatches(retired);
            child.close();
        }
        children.clear();
        return retired;
    }

    private synchronized void invalidateWatches(Set<DirtyMarkTransfer> retired) {
        watches.forEach((mark, group) -> {
            if (mark != null && group.values().stream().anyMatch(watch -> watch.active)) retired.add(mark);
        });
        watches.clear();
    }
}

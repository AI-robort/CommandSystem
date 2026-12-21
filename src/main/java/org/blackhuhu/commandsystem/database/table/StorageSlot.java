package org.blackhuhu.commandsystem.database.table;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.database.bridge.ChangeSignal;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;

/** 表中一个存储键的加载、占用和更新。读可并发，更新等已进入的操作完成，并拦住后来的操作。 */
public final class StorageSlot {
    private final Object tree;
    private final AccountTable table;
    private final List<String> path;
    private final StorageIO io;
    private final Supplier<CompletionStage<DataStorage>> factory;
    private final Map<String, StorageSlot> children = new ConcurrentHashMap<>();
    private final Set<CompletableFuture<Void>> calls = new HashSet<>();
    private final ChangeSignal changes = new ChangeSignal();
    private CompletableFuture<Void> updates = CompletableFuture.completedFuture(null);
    private CompletableFuture<DataStorage> loading;
    private DataObject initial = new org.blackhuhu.commandsystem.util.data_object.DataObject();
    private volatile DataStorage ready;
    private boolean closed;

    StorageSlot(AccountTable table, String key, StorageIO io, Supplier<CompletionStage<DataStorage>> factory) {
        this(table, new Object(), List.of(key), io, factory);
    }

    private StorageSlot(AccountTable table, Object tree, List<String> path, StorageIO io,
                        Supplier<CompletionStage<DataStorage>> factory) {
        this.table = table;
        this.tree = tree;
        this.path = path;
        this.io = io;
        this.factory = factory;
    }

    public ChangeSignal changes() {
        return changes;
    }

    public StorageSlot child(String key) {
        synchronized (tree) {
            if (closed) throw new IllegalStateException("数据表已关闭");
            return children.computeIfAbsent(key, name -> {
                var keys = new ArrayList<>(path);
                keys.add(name);
                return new StorageSlot(table, tree, List.copyOf(keys), io, () -> invoke(parent -> {
                    var create = parent.childFactory(name);
                    if (create == null) return CompletableFuture.failedFuture(new NoSuchElementException(name));
                    return CompletableFuture.<DataStorage>supplyAsync(create::get);
                }));
            });
        }
    }

    DataStorage instance() {
        return ready;
    }

    private boolean releaseChild(DataStorage parent, String key) {
        var child = children.get(key);
        return child != null && child.release(() -> ready == parent);
    }

    Stream<DataStorage> instances() {
        return Stream.concat(Stream.ofNullable(ready), children.values().stream().flatMap(StorageSlot::instances));
    }

    /** 由模块在本次同步初始化中决定是否读档。回调最多执行一次。 */
    private static final class InitialLoad implements Runnable, AutoCloseable {
        private Thread owner = Thread.currentThread();
        private Runnable action;

        InitialLoad(Runnable action) { this.action = action; }

        @Override public void run() {
            if (Thread.currentThread() != owner) throw new IllegalStateException("读档只允许在本次 init 内执行");
            var load = action;
            action = null;
            if (load != null) load.run();
        }

        @Override public void close() {
            owner = null;
            action = null;
        }
    }

    private static void initialize(DataStorage storage, DataObject data, Runnable restore) {
        try (var load = new InitialLoad(restore)) {
            storage.init(data, load);
        }
    }

    private CompletionStage<DataStorage> load() {
        synchronized (tree) {
            if (ready != null) return CompletableFuture.completedFuture(ready);
            if (loading == null || loading.isCompletedExceptionally()) {
                DataObject data = initial;
                loading = factory.get().thenApplyAsync(storage -> {
                    if (storage instanceof DataStorage.Parent parent)
                        parent.attach(table, key -> releaseChild(parent, key));
                    initialize(storage, data, () -> io.load(path, storage));
                    ready = storage;
                    return storage;
                }).toCompletableFuture();
            }
            return loading;
        }
    }

    public <R> CompletionStage<R> invoke(Function<DataStorage, CompletionStage<R>> operation) {
        var finished = new CompletableFuture<Void>();
        CompletableFuture<Void> before;
        synchronized (tree) {
            if (closed) return CompletableFuture.failedFuture(new IllegalStateException("数据表已关闭"));
            before = updates;
            calls.add(finished);
        }
        var result = before.thenCompose(ignored -> load()).thenCompose(operation);
        return result.whenComplete((value, failure) -> {
            synchronized (tree) {
                calls.remove(finished);
            }
            finished.complete(null);
        }).minimalCompletionStage();
    }

    CompletionStage<Void> update(DataObject data) {
        var value = org.blackhuhu.commandsystem.util.data_object.DataObject.copyOf(Objects.requireNonNull(data));
        synchronized (tree) {
            if (closed) return CompletableFuture.failedFuture(new IllegalStateException("数据表已关闭"));
            var previous = CompletableFuture.allOf(calls.toArray(CompletableFuture[]::new));
            var changed = CompletableFuture.allOf(previous, updates).thenRunAsync(() -> {
                if (ready != null) initialize(ready, value, null);
                initial = value;
                markDirty();
            });
            updates = changed.handle((unused, failure) -> null);
            return changed.minimalCompletionStage();
        }
    }

    public void markDirty() {
        changes.changed();
        children.values().forEach(StorageSlot::markDirty);
    }

    /** 普通世界保存只采集空闲树，不与正在执行的异步操作争用同一实例。 */
    void checkpoint() {
        synchronized (tree) {
            if (!closed && !busy()) saveTree(false);
        }
    }

    private void collect(StorageIO.Batch next, boolean releasing) {
        for (var child : children.values()) child.collect(next, releasing);
        if (ready == null) return;
        try {
            next.save(path, ready);
            if (releasing) ready.saveOnRelease();
        } catch (RuntimeException failure) {
            throw new IllegalStateException("保存数据失败 " + path, failure);
        }
    }

    private void saveTree(boolean releasing) {
        var next = io.beginSave();
        collect(next, releasing);
        next.commit();
    }

    void save() {
        synchronized (tree) {
            if (busy()) throw new IllegalStateException("存储仍在使用 " + path);
            saveTree(true);
        }
    }

    private boolean busy() {
        return !calls.isEmpty() || !updates.isDone() || children.values().stream().anyMatch(StorageSlot::busy);
    }

    private void reset() {
        children.values().forEach(StorageSlot::reset);
        ready = null;
        loading = null;
    }

    boolean release() {
        return release(() -> true);
    }

    private boolean release(BooleanSupplier ownerValid) {
        synchronized (tree) {
            if (!ownerValid.getAsBoolean() || closed || ready == null || busy()) return false;
            // 全部保存成功才丢弃实例。保留键、初值和已签发的未绑定方法。
            saveTree(true);
            reset();
        }
        markDirty();
        return true;
    }

    CompletableFuture<Void> drain() {
        synchronized (tree) {
            closed = true;
            var pending = new ArrayList<>(calls);
            pending.add(updates);
            for (var child : children.values()) pending.add(child.drain());
            return CompletableFuture.allOf(pending.toArray(CompletableFuture[]::new));
        }
    }

    void finishClose() {
        synchronized (tree) {
            saveTree(true);
            reset();
        }
    }
}

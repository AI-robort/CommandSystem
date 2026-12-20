package org.blackhuhu.commandsystem.database.table;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.database.bridge.ChangeSignal;

import java.util.HashSet;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;

/** 表中一个存储键的加载、占用和更新。读可并发，更新等已进入的操作完成，并拦住后来的操作。 */
public final class StorageSlot {
    private final Object tree;
    private final Supplier<CompletionStage<DataStorage>> factory;
    private final Map<String, StorageSlot> children = new ConcurrentHashMap<>();
    private final Set<CompletableFuture<Void>> calls = new HashSet<>();
    private final ChangeSignal changes = new ChangeSignal();
    private CompletableFuture<Void> updates = CompletableFuture.completedFuture(null);
    private CompletableFuture<DataStorage> loading;
    private DataObject initial = new org.blackhuhu.commandsystem.util.data_object.DataObject();
    private volatile DataStorage ready;
    private boolean closed;

    StorageSlot(Supplier<CompletionStage<DataStorage>> factory) {
        this(new Object(), factory);
    }

    private StorageSlot(Object tree, Supplier<CompletionStage<DataStorage>> factory) {
        this.tree = tree;
        this.factory = factory;
    }

    public ChangeSignal changes() {
        return changes;
    }

    public StorageSlot child(String key) {
        return children.computeIfAbsent(key, name -> new StorageSlot(tree, () -> invoke(parent -> {
            var create = parent.childFactory(name);
            if (create == null) return CompletableFuture.failedFuture(new NoSuchElementException(name));
            return CompletableFuture.<DataStorage>supplyAsync(create::get);
        })));
    }

    DataStorage instance() {
        return ready;
    }

    Stream<DataStorage> instances() {
        return Stream.concat(Stream.ofNullable(ready), children.values().stream().flatMap(StorageSlot::instances));
    }

    private CompletionStage<DataStorage> load() {
        synchronized (tree) {
            if (closed) return CompletableFuture.failedFuture(new IllegalStateException("数据表已关闭"));
            if (ready != null) return CompletableFuture.completedFuture(ready);
            if (loading == null || loading.isCompletedExceptionally()) {
                DataObject snapshot = initial;
                loading = factory.get().thenApplyAsync(storage -> {
                    storage.init(snapshot);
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
                if (ready != null) ready.init(value);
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

    void save() {
        children.values().forEach(StorageSlot::save);
        DataStorage storage = ready;
        if (storage != null) storage.saveOnRelease();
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
        synchronized (tree) {
            if (closed || ready == null || busy()) return false;
            // 全部保存成功才丢弃实例。保留键、初值和已签发的未绑定方法。
            save();
            reset();
        }
        markDirty();
        return true;
    }

    CompletionStage<Void> close() {
        CompletableFuture<Void> drained;
        synchronized (tree) {
            closed = true;
            drained = CompletableFuture.allOf(calls.toArray(CompletableFuture[]::new));
        }
        var descendants = children.values().stream().map(child -> child.close().toCompletableFuture())
                .toArray(CompletableFuture[]::new);
        return CompletableFuture.allOf(drained, updates, CompletableFuture.allOf(descendants)).thenRun(() -> {
            if (ready != null) ready.saveOnRelease();
            ready = null;
            loading = null;
        });
    }
}

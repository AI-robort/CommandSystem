package org.blackhuhu.commandsystem.subsystem.database;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;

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
    private final Map<DirtyMarkTransfer, Map<Query, Watch>> watches = new WeakHashMap<>();
    private volatile Module loaded;
    private volatile boolean closing;

    StorageSlot(ModuleHandle<?> handle) {
        this.handle = handle;
    }

    Module get() {
        synchronized (handle) {
            if (closing) throw new IllegalStateException("存储已关闭");
            return loaded = handle.get();
        }
    }

    CompletionStage<DataObject> read(String key, DataObject args, DirtyMarkTransfer target,
                                    DataGetter.Watch<Module, CompletionStage<DataObject>> getter,
                                    BooleanSupplier valid) {
        var result = handle.invoke(module -> {
            loaded = module;
            check(valid);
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
        result.whenComplete((ignored, failure) -> {
            if (closing) release();
        });
        return result;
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
            if (!closing && listening()) return false;
            if (!handle.release()) return false;
            loaded = null;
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

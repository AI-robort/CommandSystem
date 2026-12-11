package org.blackhuhu.commandsystem.subsystem.database;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaCodeLibrary;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.subsystem.database.lua_code_library.LuaCodeLibraryImpl;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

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

    /** 绑定和首次读档成功后才让另一个查询或存档看到新库。 */
    Module getLua(Consumer<LuaCodeLibraryImpl> bind) {
        synchronized (handle) {
            if (closing) throw new IllegalStateException("存储已关闭");
            if (loaded != null) return loaded;
            var library = (LuaCodeLibraryImpl) handle.get();
            try {
                bind.accept(library);
                return loaded = library;
            } catch (RuntimeException failure) {
                // 由 read 首次装载时句柄仍被 invoke 占用，失败的实例不能发布，下次仍须绑定。
                if (handle.release()) library.close();
                throw failure;
            }
        }
    }

    LuaCodeLibrary.Snapshot luaSnapshot() {
        while (true) {
            Module current;
            synchronized (handle) {
                current = loaded;
            }
            if (!(current instanceof LuaCodeLibraryImpl library)) return null;
            // 执行中的 Lua 方法可能再次查询数据库，不能持有句柄锁等待脚本让出执行权。
            try {
                return library.snapshot();
            } catch (IllegalStateException failure) {
                if (loaded == library) throw failure;
                // 取得引用后空闲库刚被释放，重新检查是否已有新库。
            }
        }
    }

    CompletionStage<DataObject> read(String key, DataObject args, DirtyMarkTransfer target,
                                    DataGetter.Watch<Module, CompletionStage<DataObject>> getter,
                                    BooleanSupplier valid, Consumer<LuaCodeLibraryImpl> bind) {
        var result = handle.invoke(module -> {
            check(valid);
            if (bind != null) getLua(bind);
            else loaded = module;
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
        Module current;
        synchronized (handle) {
            current = loaded;
            if (!(current instanceof LuaCodeLibraryImpl)) return releaseHandle();
        }
        var library = (LuaCodeLibraryImpl) current;
        if (!closing && library.busy()) return false;
        try {
            return library.boundary(() -> {
                if (!closing && library.busy()) return false;
                synchronized (handle) {
                    if (loaded != library || !releaseHandle()) return false;
                }
                library.close();
                return true;
            });
        } catch (IllegalStateException failure) {
            if (loaded != library) return false;
            throw failure;
        }
    }

    private boolean releaseHandle() {
        if (!closing && listening()) return false;
        if (!handle.release()) return false;
        loaded = null;
        return true;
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

package org.blackhuhu.commandsystem.database.file_web;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.database.bridge.ChangeSignal;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Supplier;

/** 相同路径的并发读取只做一次。正在使用的版本由根句柄和读取桥保活，缓存不阻止整环回收。 */
final class WebGraphCache<T extends WebGraphCache.Version> {
    static final class Failure extends RuntimeException {
        @java.io.Serial private static final long serialVersionUID = 1L;
        final transient List<String> attempted;
        Failure(String code) { this(code, List.of()); }
        Failure(String code, List<String> attempted) {
            super(code);
            this.attempted = attempted;
        }
    }

    /** 旧版本一旦变脏就不再置净。重读成功后发布另一份版本及其独立的依赖。 */
    static final class Signal {
        private final ChangeSignal listeners = new ChangeSignal();
        final DirtyMarkTransfer dirty = new DirtyMarkTransfer(listeners::changed);

        void subscribe(DirtyMarkTransfer reader) {
            listeners.watch(reader);
            if (dirty.isDirty()) reader.markDirty();
        }
    }

    static class Version {
        final WebPath path;
        final Signal signal;

        Version(WebPath path, Signal signal) {
            this.path = path;
            this.signal = signal;
        }
    }

    private final Map<WebPath, WeakReference<T>> published = new WeakHashMap<>();
    private final Map<WebPath, CompletableFuture<T>> loading = new HashMap<>();
    private boolean closed;

    T get(WebPath path, Supplier<T> load) {
        return get(path, load, true);
    }

    private T get(WebPath path, Supplier<T> load, boolean retry) {
        CompletableFuture<T> task;
        boolean first;
        synchronized (this) {
            if (closed) throw new Failure("REAPPLY");
            var ref = published.get(path);
            T cached = ref == null ? null : ref.get();
            if (cached != null && !cached.signal.dirty.isDirty()) return cached;
            task = loading.get(path);
            first = task == null;
            if (first) {
                task = new CompletableFuture<>();
                loading.put(path, task);
            }
        }
        if (!first) {
            try {
                return task.join();
            } catch (CompletionException failure) {
                // 首位加载者可能已掉线。等待者仍有自己的账号授权，可独立重试一次。
                if (retry && failure.getCause() instanceof Failure error && "REAPPLY".equals(error.getMessage()))
                    return get(path, load, false);
                throw failure;
            }
        }
        try {
            T value = load.get();
            synchronized (this) {
                if (closed || value.signal.dirty.isDirty()) throw new Failure("REAPPLY");
                // WeakHashMap 更新等值项时保留旧键，须让当前版本持有本次登记的键。
                published.remove(path);
                published.put(value.path, new WeakReference<>(value));
                loading.remove(path);
            }
            task.complete(value);
            return value;
        } catch (RuntimeException | Error failure) {
            synchronized (this) { loading.remove(path, task); }
            task.completeExceptionally(failure);
            throw failure;
        }
    }

    synchronized void close() {
        closed = true;
        published.clear();
    }
}

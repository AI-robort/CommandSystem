package org.blackhuhu.commandsystem.subsystem.database.file_source;

import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.sub_system.command_system.CommandSystem;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.subsystem.database.DatabasePaths;
import org.blackhuhu.commandsystem.subsystem.database.cache.CacheImpl;
import org.blackhuhu.commandsystem.util.infrastructure.ProducerStamp;
import org.blackhuhu.commandsystem.util.infrastructure.file_watch.FileWatcherImpl;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;

/** 某个存储范围的一代目录。换包直接废弃整代，异步操作永远不能跟到下一个目录。 */
public final class RootFiles implements FileSource.Indexed, AutoCloseable {
    private record Revision(long value) implements Stamp {
        @Override public boolean same(Stamp other) { return other != null && value == other.value(); }
    }

    private static final class Listener {
        boolean active;
        int pending;
    }

    private static final class Tracked {
        final Map<DirtyMarkTransfer, Listener> marks = new WeakHashMap<>();
        FileSources.Entry entry;
        int pending;
        boolean loaded;
    }

    private final String key;
    private final String pack;
    private volatile Stamp stamp;
    private final FileSources files;
    private final Cache cache;
    private final FileWatcherImpl watcher = new FileWatcherImpl();
    private final Map<String, Tracked> tracked = new HashMap<>();
    private final Map<Path, Tracked> watched = new HashMap<>();
    private volatile boolean closed;

    public static String packName(String name) {
        return FileSources.validPack(name) || GameResources.pack(name) != null ? name : null;
    }

    public RootFiles(CacheImpl cache, String key, String selected) {
        this(cache, key, selected, null);
    }

    public RootFiles(CacheImpl cache, String key, String selected, GameResources resources) {
        this.key = key;
        pack = ControlPack.KEY.equals(key) ? packName(selected) : null;
        var resourcePack = GameResources.pack(pack);
        boolean mounted = GameResources.source(key) || resourcePack != null;
        boolean fixed = GameResources.BUILTIN.equals(key) || resourcePack != null && pack.startsWith(GameResources.BUILTIN + ":");
        if (mounted) files = new FileSources(Objects.requireNonNull(resources).new Mount(fixed, resourcePack));
        else files = CommandSystem.KEY.equals(key) || pack != null ? FileSources.openRoot(DatabasePaths.root(), pack) : null;
        stamp = revision();
        this.cache = cache.observed(() -> {}, this::live);
        if (mounted && !fixed) resources.subscribe(this);
    }

    private static Stamp revision() {
        var clock = new ProducerStamp();
        clock.now();
        return new Revision(clock.value());
    }

    /** 同一份文件保留身份，失效缓存戳。所有相关根先完成换戳，再统一发送通知。 */
    synchronized void resourceChanged(Set<DirtyMarkTransfer> marks) {
        if (closed) return;
        stamp = revision();
        for (var file : tracked.values()) {
            if (file.entry != null) file.entry.invalidate();
            marks.addAll(file.marks.keySet());
        }
    }

    public boolean live() { return !closed; }
    public boolean available() { return files != null; }
    public Stamp stamp() { return stamp; }
    public Optional<String> currentKey() { return Optional.ofNullable(pack); }

    private void check() {
        if (closed) throw new CancellationException("文件根已切换");
    }

    @Override public List<String> fileKeys() {
        return fileKeys(ignored -> Optional.empty());
    }

    List<String> fileKeys(Function<String, Optional<Set<String>>> children) {
        check();
        if (files == null) return List.of();
        try {
            var paths = files.fileKeys(folder -> {
                check();
                return children.apply(folder);
            });
            check();
            return paths;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @Override public CompletionStage<Snapshot> readFile(String path, DirtyMarkTransfer dirty) {
        return request(path, dirty, cache::read);
    }

    @Override public <T> CompletionStage<T> bakeFile(String path, Cache.Baker<Snapshot, T> baker,
                                                     DirtyMarkTransfer dirty) {
        return request(path, dirty, entry -> cache.bake(entry, baker));
    }

    /** 先记录原标记，后在后台检查路径并开始监听。调用方提前退订后，迟到结果不能恢复它。 */
    private <T> CompletionStage<T> request(String path, DirtyMarkTransfer dirty,
                                           Function<FileSources.Entry, CompletionStage<T>> call) {
        if (files == null) return CompletableFuture.failedFuture(new IllegalStateException("当前没有选中的控制包"));
        Tracked file;
        FileSources.Entry ready;
        Listener listener;
        synchronized (this) {
            check();
            file = tracked.computeIfAbsent(path, ignored -> new Tracked());
            file.pending++;
            ready = file.entry;
            listener = dirty == null ? null : file.marks.computeIfAbsent(dirty, ignored -> new Listener());
            if (listener != null) listener.pending++;
        }
        // 复用已登记的来源，实际路径和版本仍由缓存每次在后台重新核验。
        var prepared = ready != null ? CompletableFuture.completedFuture(ready)
                : CompletableFuture.supplyAsync(() -> prepare(path, file),
                        task -> Thread.ofVirtual().name("database-file").start(task));
        return prepared.thenCompose(call).whenComplete((value, failure) ->
                finish(path, file, listener, failure == null));
    }

    private synchronized void finish(String path, Tracked file, Listener listener, boolean success) {
        check();
        if (listener != null) {
            if (success) listener.active = true;
            if (--listener.pending == 0 && !listener.active) file.marks.values().remove(listener);
        }
        if (success) file.loaded = true;
        // 首次加载失败不留下目录监听，已有缓存仍需收到等长、同时间戳的修改通知。
        if (--file.pending == 0 && !file.loaded) {
            tracked.remove(path, file);
            if (file.entry != null) {
                if (file.entry.path() != null && watched.remove(file.entry.path(), file)) watcher.unwatch(file.entry.path());
                file.entry.forget();
            }
        }
    }

    private FileSources.Entry prepare(String path, Tracked file) {
        check();
        var entry = files.source(key + ":" + path);
        synchronized (this) {
            check();
            if (file.entry == null) {
                if (entry.path() != null) {
                    try {
                        watcher.watch(entry.path());
                    } catch (IOException failure) {
                        entry.forget();
                        throw new UncheckedIOException(failure);
                    }
                    watched.put(entry.path(), file);
                }
                file.entry = entry;
            }
            return file.entry;
        }
    }

    @Override public synchronized void unwatchFile(String path, DirtyMarkTransfer dirty) {
        Tracked file = tracked.get(path);
        if (file != null) file.marks.remove(dirty);
    }

    /** 文件通知只换戳和置脏，缓存命中及未带标记的读取也需要跟踪原文件是否已变。 */
    public void poll() {
        Set<DirtyMarkTransfer> changed = new HashSet<>();
        synchronized (this) {
            if (closed) return;
            for (Path path : watcher.poll()) {
                var file = watched.get(path);
                if (file == null) continue;
                file.entry.invalidate();
                changed.addAll(file.marks.keySet());
            }
        }
        changed.forEach(DirtyMarkTransfer::markDirty);
    }

    /** 先撤销旧请求，等存储发布新根并释放写锁后再通知调用方。 */
    public synchronized Runnable retire() {
        if (closed) return () -> {};
        closed = true;
        Set<DirtyMarkTransfer> changed = new HashSet<>();
        for (var file : tracked.values()) changed.addAll(file.marks.keySet());
        tracked.clear();
        watched.clear();
        watcher.close();
        return () -> changed.forEach(DirtyMarkTransfer::markDirty);
    }

    @Override public void close() { retire().run(); }
}

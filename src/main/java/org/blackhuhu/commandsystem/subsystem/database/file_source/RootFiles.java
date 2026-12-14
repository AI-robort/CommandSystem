package org.blackhuhu.commandsystem.subsystem.database.file_source;

import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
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
    private final TransferredFiles transferred;
    private final Cache cache;
    private final FileWatcherImpl watcher = new FileWatcherImpl();
    private final Map<String, Tracked> tracked = new HashMap<>();
    private final Map<Path, Tracked> watched = new HashMap<>();
    private volatile boolean closed;

    public static String packName(String name) {
        if (name != null && name.startsWith("custom:") && FileSources.validPack(name.substring(7))) return name;
        return FileSources.validPack(name) || GameResources.pack(name) != null ? name : null;
    }

    /** 注册目录和磁盘文件共用段名规则，额外拒绝可伪造 ZIP 根的目录名。 */
    public static boolean validFolder(String name) {
        return FileSources.validName(name) && !name.toLowerCase(java.util.Locale.ROOT).endsWith(".zip");
    }

    /** 与普通配置的读取边界一致。注册子项不得在缓存、安装包或展示副本里生成文件夹。 */
    public static boolean reservedFolder(String name) {
        return FileSources.reserved(name);
    }

    /** 由所属存储的胜出声明挂接目录，不从前缀推断磁盘路径。 */
    public static RootFiles directory(CacheImpl cache, String key, String directory) {
        return new RootFiles(cache, key, FileSources.openDirectory(DatabasePaths.root(), directory));
    }

    private RootFiles(CacheImpl cache, String key, FileSources files) {
        this.key = key;
        this.pack = null;
        this.transferred = null;
        this.files = files;
        stamp = revision();
        this.cache = cache.observed(() -> {}, this::live);
    }

    String fullKey(String relative) { return key + ":" + relative; }

    public RootFiles(CacheImpl cache, String key, String selected, GameResources resources) {
        this.key = key;
        pack = ControlPack.KEY.equals(key) ? packName(selected) : null;
        var resourcePack = GameResources.pack(pack);
        var remote = resources.remote(pack);
        transferred = remote == null ? null : new TransferredFiles(pack, remote, cache);
        var index = resources.packs();
        boolean indexed = pack != null && index != null && index.contains(pack);
        boolean mounted = GameResources.source(key) || resourcePack != null;
        boolean fixed = GameResources.BUILTIN.equals(key) || resourcePack != null && pack.startsWith(GameResources.BUILTIN + ":");
        if (indexed) files = new FileSources(resources.new Mount(pack));
        else if (remote != null || pack != null && pack.startsWith("custom:")) files = null;
        else if (mounted) files = new FileSources(resources.new Mount(fixed, resourcePack));
        else files = pack != null ? FileSources.openPack(DatabasePaths.root(), pack) : null;
        stamp = revision();
        this.cache = cache.observed(() -> {}, this::live);
        if (indexed || mounted && !fixed && remote == null) resources.subscribe(this);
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
    public boolean available() { return files != null || transferred != null; }
    public Stamp stamp() { return stamp; }
    public Optional<String> currentKey() { return Optional.ofNullable(pack); }

    private void check() {
        if (closed) throw new CancellationException("文件根已切换");
    }

    @Override public List<String> fileKeys() {
        check();
        if (transferred != null) return transferred.knownKeys();
        return listFiles();
    }

    /** 只在数据库枚举工作线程调用。主线程的同步视图仅读已同步的列表。 */
    public List<String> listFiles() {
        return fileKeys(ignored -> Optional.empty());
    }

    List<String> fileKeys(Function<String, Optional<Set<String>>> children) {
        check();
        if (transferred != null) return transferred.syncKeys();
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
        if (transferred != null) return transferred.readFile(path, dirty);
        return request(path, dirty, cache::read);
    }

    @Override public <T> CompletionStage<T> bakeFile(String path, Cache.Baker<Snapshot, T> baker,
                                                     DirtyMarkTransfer dirty) {
        if (transferred != null) return transferred.bakeFile(path, baker, dirty);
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
        var entry = files.source(fullKey(path));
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
        if (transferred != null) transferred.unwatchFile(path, dirty);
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
        return () -> {
            if (transferred != null) transferred.close();
            changed.forEach(DirtyMarkTransfer::markDirty);
        };
    }

    @Override public void close() { retire().run(); }
}

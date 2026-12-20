package org.blackhuhu.commandsystem.database.cache;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.database.cache.BakeWorker;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.file_watch.FileWatchService;
import org.blackhuhu.commandsystem.database.bridge.ChangeSignal;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** 本端唯一的烘焙队列。磁盘、快照和待写批次只由队列线程操作，异步桥完成前不占用线程。 */
public final class BakeQueue implements BakeWorker {
    private static final System.Logger LOG = System.getLogger(BakeQueue.class.getName());
    private static final int BATCH_BYTES = 8 << 20;

    public record Key(String scope, String handle, String operation) {
        Path path(Path root) {
            // 业务键不直接进入路径，长度前缀消除两个键之间的拼接歧义。
            String name = handle.length() + ":" + handle + operation;
            return root.resolve(scope).resolve(UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)) + ".csb");
        }
    }

    /** 跨端只传本次成品的随机标识，不传保存位置和账号。 */
    public record Product(UUID id, DataObject data) {}
    private record Job(Key key, long generation, CompletableFuture<DataObject> result) {}
    private record Pending(long generation, byte[] bytes) {}

    private final Map<Key, Entry> entries = new ConcurrentHashMap<>();
    private final Set<Job> jobs = ConcurrentHashMap.newKeySet();
    private final Map<Entry, Pending> pending = new LinkedHashMap<>();
    private final ScheduledExecutorService worker;
    private final DataFileReader files;
    private final Path directory;
    private int pendingBytes;
    private volatile boolean closed;

    public BakeQueue(String side, Path directory, DataFileReader files) {
        this.files = files;
        this.directory = directory;
        worker = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform()
                .name("CommandSystem-Bake-" + side).daemon(true).factory());
        worker.scheduleWithFixedDelay(this::writeBatch, 30, 30, TimeUnit.SECONDS);
    }

    public Entry entry(Key key, ChangeSignal changes, Path file) {
        var entry = entries.computeIfAbsent(key, k -> new Entry(k, file));
        if (!java.util.Objects.equals(file, entry.source))
            throw new IllegalArgumentException("同一成品必须使用相同的源文件");
        if (changes.watch(entry.dirty)) entry.invalidate();
        return entry;
    }

    /** 账号销毁或客户端换号只清理所属私有成品，保留系统和通用成品。 */
    public void discard(String scope) {
        entries.forEach((key, entry) -> {
            if (key.scope.equals(scope) && entries.remove(key, entry)) entry.invalidate();
        });
    }

    public final class Entry {
        private final Key key;
        private final Path file;
        private final Path source;
        private final ChangeSignal changes = new ChangeSignal();
        private final DirtyMarkTransfer dirty = new DirtyMarkTransfer(this::invalidate);
        private long generation;
        private Job running;
        private Product product;
        private boolean diskValid = true;

        private Entry(Key key, Path source) {
            this.key = key;
            this.source = source;
            this.file = key.path(directory);
        }

        public ChangeSignal changes() {
            return changes;
        }

        /** 缓存本身仍依赖源文件，即使签发它的界面已释放也要能失效。 */
        public void watchFile(FileWatchService watcher) throws IOException {
            watcher.watch(source, dirty);
        }

        public synchronized Product product() {
            return source == null || Files.isRegularFile(source) ? product : null;
        }

        /** 上线时只查已有成品。可加入正在烘焙的任务，磁盘未命中时不调用玩家业务。 */
        public CompletionStage<Product> existing(BooleanSupplier allowed) {
            return read(allowed, null).thenApply(result -> {
                Product current = product();
                return current != null && current.data() == result && allowed.getAsBoolean() ? current : null;
            });
        }

        public void invalidate() {
            dirty.markClean();
            Job obsolete;
            synchronized (this) {
                generation++;
                product = null;
                diskValid = false;
                obsolete = running;
                running = null;
            }
            changes.changed();
            if (obsolete != null) {
                jobs.remove(obsolete);
                obsolete.result.complete(IssuedHandle.error("STALE"));
            }
            if (!closed) worker.execute(() -> {
                synchronized (this) {
                    if (diskValid) return;
                }
                removeFile(file);
            });
        }

        public CompletionStage<DataObject> read(BooleanSupplier allowed, Supplier<CompletionStage<DataObject>> load) {
            Job job;
            synchronized (this) {
                if (closed) return CompletableFuture.completedFuture(IssuedHandle.error("CLOSED"));
                if (product != null) return CompletableFuture.completedFuture(product.data());
                if (running == null) {
                    var created = new Job(key, generation, new CompletableFuture<>());
                    running = created;
                    jobs.add(created);
                    worker.execute(() -> start(created, allowed, load));
                }
                job = running;
            }
            // 排队期间原发起者失效，其他仍获准的调用方用自己的授权重新发起。
            return job.result.thenCompose(result -> result == null && load != null && allowed.getAsBoolean()
                    ? read(allowed, load)
                    : CompletableFuture.completedFuture(result == null && load != null ? IssuedHandle.error("REAPPLY") : result));
        }

        private void start(Job job, BooleanSupplier allowed, Supplier<CompletionStage<DataObject>> load) {
            try {
                boolean checkDisk;
                synchronized (this) {
                    if (running != job) return;
                    checkDisk = diskValid;
                }
                if (!allowed.getAsBoolean()) {
                    finish(job, null, null, false);
                    return;
                }
                if (source != null && !Files.isRegularFile(source)) {
                    finish(job, IssuedHandle.error("FILE_NOT_FOUND"), null, false);
                    return;
                }
                if (checkDisk && Files.isRegularFile(file) && (source == null ||
                        Files.getLastModifiedTime(source).compareTo(Files.getLastModifiedTime(file)) <= 0)) {
                    var saved = files.reader(file);
                    if (!IssuedHandle.failed(saved)) {
                        finish(job, saved, null, false);
                        return;
                    }
                }
                if (load == null || !allowed.getAsBoolean()) {
                    finish(job, null, null, false);
                    return;
                }
                load.get().whenComplete((value, failure) -> {
                    if (!closed) worker.execute(() -> {
                        try {
                            if (failure == null && value == null)
                                finish(job, null, new IllegalStateException("原始桥没有返回数据"), false);
                            else finish(job, allowed.getAsBoolean() ? value : null, failure, true);
                        } catch (RuntimeException error) {
                            finish(job, null, error, false);
                        }
                    });
                });
            } catch (IOException | RuntimeException failure) {
                finish(job, null, failure, false);
            }
        }

        private void finish(Job job, DataObject data, Throwable failure, boolean persist) {
            byte[] snapshot = null;
            if (failure == null && !IssuedHandle.failed(data)) {
                try {
                    snapshot = BakeSnapshot.encode(data);
                } catch (RuntimeException invalid) {
                    LOG.log(System.Logger.Level.WARNING, "不缓存无法完整编码的成品 " + key.handle, invalid);
                }
            }
            synchronized (this) {
                if (running != job) return;
                running = null;
                if (snapshot != null) product = new Product(UUID.randomUUID(), data);
            }
            jobs.remove(job);
            if (failure != null) job.result.completeExceptionally(failure);
            else job.result.complete(data);
            if (persist && snapshot != null) {
                var previous = pending.put(this, new Pending(job.generation, snapshot));
                pendingBytes += snapshot.length - (previous == null ? 0 : previous.bytes.length);
                if (pendingBytes >= BATCH_BYTES) writeBatch();
            }
        }

        private void write(Pending item) {
            synchronized (this) {
                if (generation != item.generation || product == null) return;
            }
            if (!files.write(file, BakeSnapshot.decode(item.bytes))) {
                LOG.log(System.Logger.Level.WARNING, "写入烘焙成品失败 " + file);
                return;
            }
            synchronized (this) {
                if (generation == item.generation) {
                    diskValid = true;
                    return;
                }
            }
            removeFile(file);
        }
    }

    private static void removeFile(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException error) {
            LOG.log(System.Logger.Level.WARNING, "清理失效成品失败 " + path, error);
        }
    }

    private void writeBatch() {
        pending.forEach((entry, item) -> {
            try {
                entry.write(item);
            } catch (RuntimeException failure) {
                LOG.log(System.Logger.Level.WARNING, "保存成品失败 " + entry.file, failure);
            }
        });
        pending.clear();
        pendingBytes = 0;
    }

    @Override public Optional<String> current() {
        return jobs.stream().findFirst().map(job -> job.key.handle + " / " + job.key.operation);
    }

    @Override public CompletionStage<Void> flush() {
        return CompletableFuture.runAsync(this::writeBatch, worker);
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        jobs.forEach(job -> job.result.complete(IssuedHandle.error("CLOSED")));
        jobs.clear();
        worker.execute(this::writeBatch);
        worker.close();
        entries.clear();
    }
}

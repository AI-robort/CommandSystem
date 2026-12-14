package org.blackhuhu.commandsystem.subsystem.database.cache;

import com.google.common.collect.MapMaker;
import org.blackhuhu.commandsystem.api.database.RegistrationPath;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.subsystem.database.DatabasePaths;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;

/** 当前数据库范围的缓存。文件目录由上层按端、存档和账号隔离。 */
public final class CacheImpl implements Cache, AutoCloseable {
    /** 缓存是数据库内建项，不要求业务模块注册，也不为建目录创建缓存实例。 */
    public static final class Directories extends RegistrationPath {
        public static final String ROOT = "cache";
        public static final Directories INSTANCE = new Directories();
        public final RegistrationPath local = new RegistrationPath(this, "local");
        public final RegistrationPath client = new RegistrationPath(this, "client");
        public final RegistrationPath server = new RegistrationPath(this, "server");

        private Directories() { super(null, ROOT); }

        @Override public List<RegistrationPath> directories() {
            return List.of(local, client, server);
        }
    }

    private static final Object RAW = new Object();
    private static final Runnable SILENT = () -> {};
    private static final BooleanSupplier ALWAYS = () -> true;

    // weakKeys 按对象身份比较。已完成的任务只保存结果，不反向持有来源或烘焙器。
    private final ConcurrentMap<Source<?>, Versions> sources = new MapMaker().weakKeys().makeMap();
    private final ConcurrentMap<Path, Work<?>> products = new ConcurrentHashMap<>();
    private final Map<Thread, CompletableFuture<?>> requests = new ConcurrentHashMap<>();
    private final Map<String, List<Part>> batches = new HashMap<>();
    private final BakeMonitor monitor = new BakeMonitor();
    private final Path directory;
    private volatile boolean closed;

    public CacheImpl() {
        this(DatabasePaths.localCache());
    }

    public CacheImpl(Path directory) {
        this.directory = directory.toAbsolutePath().normalize();
    }

    public boolean isClosed() {
        return closed;
    }

    /** 与缓存同寿命的本地监听入口，账号视图不对外暴露其他账号的监视器。 */
    public BakeMonitor monitor() { return monitor; }

    public Cache observed(Runnable onMiss) {
        return observed(onMiss, ALWAYS);
    }

    /** 在途的按需补烘。只查看已经开始计算的产物，不访问来源或查询磁盘。 */
    public Optional<Bake.Progress> progress(String moduleKey) {
        List<Part> snapshot;
        synchronized (batches) {
            var parts = batches.get(moduleKey);
            if (parts == null) return Optional.empty();
            snapshot = List.copyOf(parts);
        }
        // 账号检查可能使用宿主的锁，留在进度表锁外。
        int completed = 0, total = 0;
        for (Part part : snapshot) {
            if (!part.valid.getAsBoolean()) continue;
            total++;
            if (part.done) completed++;
        }
        return closed || completed == total ? Optional.empty() : Optional.of(new Bake.Progress(completed, total));
    }

    /** 观察者和绑定只属于本次等待。命中原文、内存成品或磁盘成品均不触发进度。 */
    public Cache observed(Runnable onMiss, BooleanSupplier valid) {
        return observed(onMiss, valid, null);
    }

    public Cache forBatch(BakeMonitor.Batch owner, BooleanSupplier valid) {
        return observed(owner::miss, valid, owner);
    }

    private Cache observed(Runnable onMiss, BooleanSupplier valid, BakeMonitor.Batch owner) {
        Objects.requireNonNull(onMiss);
        Objects.requireNonNull(valid);
        return new Cache() {
            @Override
            public <T> CompletionStage<T> read(Source<T> source) {
                return submit(valid, () -> load(source, versions(source), valid));
            }

            @Override
            public <S, T> CompletionStage<T> bake(Source<S> source, Baker<S, T> baker) {
                // 合并的计算因原绑定失效而重试时，同一位等待者仍只计入一项进度。
                AtomicBoolean notified = new AtomicBoolean();
                return submit(valid, () -> product(source, baker, () -> {
                    if (valid.getAsBoolean() && notified.compareAndSet(false, true)) onMiss.run();
                }, valid, owner));
            }
        };
    }

    @Override
    public <T> CompletionStage<T> read(Source<T> source) {
        return submit(ALWAYS, () -> load(source, versions(source), ALWAYS));
    }

    @Override
    public <S, T> CompletionStage<T> bake(Source<S> source, Baker<S, T> baker) {
        return submit(ALWAYS, () -> product(source, baker, SILENT, ALWAYS, null));
    }

    private <T> T load(Source<T> source, Entries entries, BooleanSupplier valid) throws Exception {
        T result = share(entries.tasks, RAW, SILENT, valid, work -> {
            verify(source, entries, valid);
            T snapshot = await(source.load(entries.stamp));
            verify(source, entries, valid);
            return snapshot;
        });
        verify(source, entries, valid);
        return result;
    }

    private <S, T> T product(Source<S> source, Baker<S, T> baker, Runnable onMiss,
                             BooleanSupplier valid, BakeMonitor.Batch owner) throws Exception {
        Entries entries = versions(source);
        T result = share(entries.tasks, baker, onMiss, valid, work -> {
            ProductFile<T> file = ProductFile.forRequest(directory, source, entries.stamp, baker);
            if (file == null) return calculate(source, entries, baker, work, valid, owner);
            // 不同模块实例可指向同一磁盘产物。在途只计算一次，落盘后释放此处的强引用。
            T value = share(products, file.path(), work::miss, valid, pending -> {
                T saved = file.read();
                if (saved != null) {
                    verify(source, entries, valid);
                    return saved;
                }
                T baked = calculate(source, entries, baker, pending, valid, owner);
                file.save(baked, () -> verify(source, entries, valid));
                verify(source, entries, valid);
                return baked;
            });
            verify(source, entries, valid);
            return value;
        });
        verify(source, entries, valid);
        return result;
    }

    private <S, T> T calculate(Source<S> source, Entries entries, Baker<S, T> baker,
                               Work<?> work, BooleanSupplier valid, BakeMonitor.Batch owner) throws Exception {
        check(valid);
        // 只有成功取得两级计算权的请求到达这里，合并等待者只接收各自的 miss 通知。
        Part part = begin(source, valid);
        BakeMonitor.Batch direct = null;
        try {
            direct = monitor.computing(part == null ? "cache" : part.moduleKey, baker, valid, owner);
            work.miss();
            S snapshot = load(source, entries, valid);
            T value = Objects.requireNonNull(baker.bake(snapshot));
            verify(source, entries, valid);
            return value;
        } finally {
            if (part != null) finish(part);
            if (direct != null) direct.complete();
        }
    }

    private Part begin(Source<?> source, BooleanSupplier valid) {
        if (!(source instanceof PersistentSource<?> persistent)) return null;
        String key = persistent.key();
        int split = key.indexOf(':');
        if (split < 1 || key.substring(0, split).isBlank() || key.substring(split + 1).isBlank()) return null;
        Part part = new Part(key.substring(0, split), valid);
        synchronized (batches) {
            if (closed) throw new StaleRequest("缓存已关闭");
            batches.computeIfAbsent(part.moduleKey, ignored -> new ArrayList<>()).add(part);
        }
        return part;
    }

    private void finish(Part part) {
        synchronized (batches) {
            part.done = true;
            var parts = batches.get(part.moduleKey);
            if (parts != null && parts.stream().allMatch(item -> item.done)) batches.remove(part.moduleKey);
        }
    }

    /** 只有同一源的版本读取串行。加载、磁盘访问和烘焙均不占用版本锁。 */
    private Entries versions(Source<?> source) throws IOException {
        Versions versions;
        synchronized (this) {
            if (closed) throw new StaleRequest("缓存已关闭");
            versions = sources.computeIfAbsent(source, key -> new Versions());
        }
        versions.lock.lock();
        try {
            Stamp stamp = Objects.requireNonNull(source.stamp());
            if (versions.current == null || !versions.current.stamp.same(stamp)) {
                versions.current = new Entries(stamp);
            }
            return versions.current;
        } finally {
            versions.lock.unlock();
        }
    }

    private void verify(Source<?> source, Entries entries, BooleanSupplier valid) throws IOException {
        check(valid);
        if (versions(source) != entries) throw new StaleRequest("缓存来源已变化");
        check(valid);
    }

    private void check(BooleanSupplier valid) {
        if (closed || !valid.getAsBoolean()) throw new StaleRequest("缓存已关闭或账号绑定已失效");
    }

    /** 每位调用方只持有自己的阶段，取消等待不会取消共用的加载或烘焙。 */
    private synchronized <T> CompletionStage<T> submit(BooleanSupplier valid, Callable<T> job) {
        if (closed) return CompletableFuture.failedFuture(new StaleRequest("缓存已关闭"));
        CompletableFuture<T> result = new CompletableFuture<>();
        Thread thread = Thread.ofVirtual().name("command-system-cache").unstarted(() -> {
            try {
                check(valid);
                T value = job.call();
                check(valid);
                result.complete(value);
            } catch (Throwable failure) {
                result.completeExceptionally(closed ? new StaleRequest("缓存已关闭") : failure);
            } finally {
                requests.remove(Thread.currentThread());
            }
        });
        requests.put(thread, result);
        thread.start();
        return result;
    }

    @Override
    public void close() {
        Map<Thread, CompletableFuture<?>> pending;
        synchronized (this) {
            if (closed) return;
            closed = true;
            pending = Map.copyOf(requests);
            requests.clear();
            sources.clear();
            products.clear();
            synchronized (batches) {
                batches.clear();
            }
        }
        monitor.close();
        pending.forEach((thread, result) -> {
            if (result.isDone() && !result.isCancelled()) return;
            thread.interrupt();
            result.completeExceptionally(new StaleRequest("缓存已关闭"));
        });
    }

    /**
     * 内存键是 RAW 或特定 Baker 对象，磁盘键包含稳定类型和版本。
     * 两种表都保证同一键对应同一结果类型。失败不占用该键，允许后续请求重试。
     */
    @SuppressWarnings("unchecked")
    private <K, T> T share(ConcurrentMap<K, Work<?>> tasks, K key, Runnable onMiss,
                            BooleanSupplier valid, Calculation<T> operation) throws Exception {
        for (;;) {
            check(valid);
            Work<T> candidate = new Work<>();
            Work<T> pending = (Work<T>) tasks.putIfAbsent(key, candidate);
            if (pending != null) {
                if (!pending.result.isDone()) pending.observe(onMiss);
                try {
                    return await(pending.result);
                } catch (StaleRequest expired) {
                    // 上一个发起者切号时，仍有权限的等待者可以自行重新取得产物。
                    check(valid);
                    continue;
                }
            }
            candidate.observe(onMiss);
            try {
                T value = Objects.requireNonNull(operation.run(candidate));
                check(valid);
                candidate.result.complete(value);
                return value;
            } catch (Throwable failure) {
                tasks.remove(key, candidate);
                candidate.result.completeExceptionally(failure);
                throw failure;
            } finally {
                candidate.missing.complete(false);
                if (tasks == products) tasks.remove(key, candidate);
            }
        }
    }

    private static <T> T await(CompletionStage<T> stage) throws Exception {
        try {
            return stage.toCompletableFuture().get();
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof Exception cause) throw cause;
            if (failure.getCause() instanceof Error cause) throw cause;
            throw failure;
        }
    }

    private static final class StaleRequest extends IllegalStateException {
        StaleRequest(String message) {
            super(message);
        }
    }

    private static final class Part {
        final String moduleKey;
        final BooleanSupplier valid;
        volatile boolean done;

        Part(String moduleKey, BooleanSupplier valid) {
            this.moduleKey = moduleKey;
            this.valid = valid;
        }
    }

    private static final class Versions {
        final ReentrantLock lock = new ReentrantLock();
        Entries current;
    }

    private static final class Entries {
        final Stamp stamp;
        final ConcurrentMap<Object, Work<?>> tasks = new MapMaker().weakKeys().makeMap();

        Entries(Stamp stamp) {
            this.stamp = stamp;
        }
    }

    private static final class Work<T> {
        final CompletableFuture<T> result = new CompletableFuture<>();
        final CompletableFuture<Boolean> missing = new CompletableFuture<>();

        void observe(Runnable onMiss) {
            if (onMiss != SILENT) missing.thenAccept(miss -> {
                if (miss) onMiss.run();
            });
        }

        void miss() {
            missing.complete(true);
        }
    }

    @FunctionalInterface
    private interface Calculation<T> {
        T run(Work<T> work) throws Exception;
    }
}

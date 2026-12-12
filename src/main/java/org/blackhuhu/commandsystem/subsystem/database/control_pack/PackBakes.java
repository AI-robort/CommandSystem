package org.blackhuhu.commandsystem.subsystem.database.control_pack;

import net.minecraft.server.packs.resources.ResourceProvider;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheRegistry;
import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackBaker;
import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackRegistry.MethodInfo;
import org.blackhuhu.commandsystem.util.data_object.DataObjectContents;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

/** 每个逻辑端有自己的工作队列。依赖在当前批次内递归求值，不向队列追加需要自己等待的任务。 */
final class PackBakes implements AutoCloseable {
    @FunctionalInterface
    interface Work<T> {
        T run(ControlPackBaker.Input input) throws IOException;
    }

    private record Key(String pack, String name) {}
    private record Published(PackSources.Identity source, Map<String, Result<DataObject>> contents) {}
    record Result<T>(Object owner, String pack, PackSources.Identity source, MethodInfo method,
                     PackInputs.Trace trace, T value) {}

    private final Object identity = new Object();
    final PackCache cache;
    private final PackSources sources;
    private final ControlPackRegistryImpl registry;
    private final DataObjectCodec objects;
    private final BiConsumer<String, String> changed;
    private final ExecutorService worker;
    private final Set<CompletableFuture<?>> pending = new HashSet<>();
    private final Map<Key, CompletableFuture<DataObject>> requests = new HashMap<>();
    private final Map<String, Published> published = new LinkedHashMap<>();
    private CompletableFuture<Void> refreshing;
    private volatile boolean closed;

    PackBakes(Path root, Supplier<? extends ResourceProvider> resources, ControlPackRegistryImpl registry,
              DataObjectCodec objects, BiConsumer<String, String> changed) {
        this(root, resources, registry, objects, changed, null);
    }

    PackBakes(Path root, Supplier<? extends ResourceProvider> resources, ControlPackRegistryImpl registry,
              DataObjectCodec objects, BiConsumer<String, String> changed, ResourceCacheRegistry stores) {
        sources = new PackSources(root, resources);
        this.registry = Objects.requireNonNull(registry);
        this.objects = Objects.requireNonNull(objects);
        this.changed = Objects.requireNonNull(changed);
        this.cache = new PackCache(registry, objects, stores);
        worker = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon(true)
                .name("CommandSystem-ControlPack-" + registry.side()).factory());
    }

    /** 调用方得到独立的 future，取消一次读取不撤销同键的其他请求。 */
    synchronized CompletableFuture<DataObject> read(String pack, String key) {
        if (pack == null || pack.isBlank() || key == null || !registry.methods().containsKey(key)) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("未选择控制包或未登记内容键 " + key));
        }
        Key id = new Key(pack, key);
        var existing = requests.get(id);
        if (existing != null && !existing.isDone()) return existing.copy();
        var result = submit(() -> load(id));
        requests.put(id, result);
        result.whenComplete((value, failure) -> {
            synchronized (PackBakes.this) { requests.remove(id, result); }
        });
        return result.copy();
    }

    synchronized boolean current(String pack, String key, DataObject value) {
        var entry = cached(new Key(pack, key));
        return !closed && entry != null && entry.value == value;
    }

    synchronized CompletableFuture<Void> refresh() {
        if (refreshing == null || refreshing.isDone()) {
            refreshing = submit(() -> {
                List<String> packs;
                synchronized (PackBakes.this) { packs = List.copyOf(published.keySet()); }
                for (var pack : packs) {
                    if (closed) break;
                    try {
                        refreshPack(pack);
                    } catch (IOException failure) {
                        // 来源撤销已在 open 中通知。来源不可用或复核期间变化不阻断其他包。
                    }
                }
                return null;
            });
        }
        return refreshing.copy();
    }

    /** 每个包一轮只打开一次；没有候选变更时无需重新遍历 ZIP 或反复核对共享依赖。 */
    private void refreshPack(String pack) throws IOException {
        Batch batch;
        try (var source = open(pack)) {
            List<String> names;
            synchronized (this) {
                var entries = published.get(pack);
                if (entries == null) return;
                names = List.copyOf(entries.contents.keySet());
            }
            batch = new Batch(pack, source);
            for (String name : names) {
                if (closed) return;
                int before = batch.staged.size();
                try {
                    batch.resolve(name);
                } catch (IOException failure) {
                    // 只撤销这次失败调用独占的候选，同一轮已完成的独立内容仍可发布。
                    while (batch.staged.size() > before) batch.staged.pollLastEntry();
                }
            }
        }
        if (!batch.staged.isEmpty()) batch.commit(batch.staged.values());
    }

    synchronized <T> CompletableFuture<T> submit(Callable<T> work) {
        if (closed) return CompletableFuture.failedFuture(new IllegalStateException("控制包队列已关闭"));
        var future = new CompletableFuture<T>();
        pending.add(future);
        worker.execute(() -> {
            try {
                if (!future.isDone() && !closed) future.complete(work.call());
            } catch (Throwable failure) {
                future.completeExceptionally(failure);
            } finally {
                synchronized (PackBakes.this) { pending.remove(future); }
            }
        });
        return future;
    }

    /** 同一队列中的外观任务为清单和各条目分别保存自己的 Result。 */
    Set<String> packs() throws IOException {
        return sources.packs();
    }

    String file(String pack, String relativePath) throws IOException {
        return sources.file(pack, relativePath);
    }

    <T> Result<T> build(String pack, Work<T> work) throws IOException {
        return build(pack, null, work);
    }

    <T> Result<T> build(String pack, PackCache.Slot<T> slot, Work<T> work) throws IOException {
        Batch batch;
        Result<T> result;
        try (var source = open(pack)) {
            batch = new Batch(pack, source);
            result = batch.restore(slot, null);
            if (result == null) result = batch.run(null, work);
        }
        batch.commit(List.of(result));
        if (!batch.restored.contains(result)) cache.save(slot, result);
        return result;
    }

    boolean valid(Result<?> result) throws IOException {
        return result != null && result.owner == identity && !validTogether(result.pack, List.of(result)).isEmpty();
    }

    /** 外观热更新按包复核清单和成品。按引用收集，避免散列或比较业务对象和大块成品。 */
    Set<Result<?>> validTogether(String pack, Collection<? extends Result<?>> results) throws IOException {
        Set<Result<?>> valid = Collections.newSetFromMap(new IdentityHashMap<>());
        if (closed || results.isEmpty()) return valid;
        try (var source = open(pack)) {
            var check = new Check(source, Map.of());
            for (var result : results) {
                if (result != null && result.owner == identity && result.pack.equals(pack) && check.valid(result)) {
                    valid.add(result);
                }
            }
        } catch (FileNotFoundException removed) {
            valid.clear();
        }
        return valid;
    }

    /** 烘焙失败时只允许回退到同一来源，不能跨目录、归档根或内置命名空间借用。 */
    boolean sameSource(Result<?> result) throws IOException {
        if (closed || result == null || result.owner != identity) return false;
        try (var source = open(result.pack)) {
            return result.source.equals(source.identity());
        } catch (FileNotFoundException removed) {
            return false;
        }
    }

    private synchronized Result<DataObject> cached(Key key) {
        Published pack = published.get(key.pack);
        return pack == null ? null : pack.contents.get(key.name);
    }

    /** 只有最外层业务读取可以回退。依赖和外观生成一律要求当前批次的有效数据。 */
    private DataObject load(Key key) throws IOException {
        try {
            Batch batch;
            Result<DataObject> result;
            try (var source = open(key.pack)) {
                batch = new Batch(key.pack, source);
                result = batch.resolve(key.name);
            }
            if (!batch.staged.isEmpty()) batch.commit(List.of(result));
            return result.value;
        } catch (IOException failure) {
            if (cached(key) != null && !closed) {
                try (var source = open(key.pack)) {
                    var old = cached(key);
                    if (old != null && old.source.equals(source.identity())) return old.value;
                }
            }
            throw failure;
        }
    }

    private PackSources.Source open(String pack) throws IOException {
        if (closed) throw new IOException("控制包队列已关闭");
        PackSources.Source source;
        try {
            source = sources.open(pack);
        } catch (FileNotFoundException missing) {
            dropReplaced(pack, null);
            throw missing;
        }
        dropReplaced(pack, source.identity());
        return source;
    }

    private void dropReplaced(String pack, PackSources.Identity source) {
        Published old;
        synchronized (this) {
            old = published.get(pack);
            if (old == null || old.source.equals(source)) return;
            published.remove(pack);
        }
        old.contents.keySet().forEach(name -> changed.accept(pack, name));
    }

    /** 先验证快照身份，再检查该版本的递归输入。菱形依赖每轮只核对一次。 */
    private final class Check {
        final PackSources.Source source;
        final PackInputs.Verification inputs;
        final Map<String, Result<DataObject>> staged;
        final Set<String> checking = new HashSet<>();
        final Map<Result<?>, Boolean> checked = new IdentityHashMap<>();

        Check(PackSources.Source source, Map<String, Result<DataObject>> staged) {
            this.source = source;
            this.inputs = new PackInputs.Verification(source);
            this.staged = staged;
        }

        boolean valid(Result<?> result) {
            if (result == null || closed || !result.source.equals(source.identity())) return false;
            Boolean known = checked.get(result);
            if (known != null) return known;
            String name = result.method == null ? null : result.method.key();
            if (name != null) {
                if (!result.method.equals(registry.methods().get(name))) return false;
                if (!checking.add(name)) return false;
            }
            boolean valid = false;
            try {
                if (!inputs.matches(result.trace)) return false;
                for (var edge : result.trace.data().entrySet()) {
                    Result<DataObject> child = staged.get(edge.getKey());
                    if (child == null) child = cached(new Key(result.pack, edge.getKey()));
                    if (child == null || child.value != edge.getValue() || !valid(child)) return false;
                }
                valid = true;
                return true;
            } finally {
                checking.remove(name);
                checked.put(result, valid);
            }
        }
    }

    private final class Batch {
        final String pack;
        final PackSources.Source source;
        final LinkedHashMap<String, Result<DataObject>> staged = new LinkedHashMap<>();
        final Set<Result<?>> restored = Collections.newSetFromMap(new IdentityHashMap<>());
        final Map<String, IOException> failures = new HashMap<>();
        final Set<String> active = new LinkedHashSet<>();
        final Check check;

        Batch(String pack, PackSources.Source source) {
            this.pack = pack;
            this.source = source;
            check = new Check(source, staged);
        }

        Result<DataObject> resolve(String name) throws IOException {
            MethodInfo info = name == null ? null : registry.methods().get(name);
            if (info == null) throw new IOException("未登记控制包内容 " + name);
            if (staged.containsKey(name)) return staged.get(name);
            if (failures.containsKey(name)) throw failures.get(name);
            if (!active.add(name)) throw new IOException("控制包内容循环依赖 " + active + " → " + name);
            try {
                var previous = cached(new Key(pack, name));
                if (check.valid(previous)) return previous;
                Result<DataObject> result = previous == null ? restore(cache.method(name), info) : null;
                if (result == null) result = run(info, input -> registry.method(name).bake(input, objects));
                if (previous != null && DataObjectContents.same(objects, previous.value, result.value)) {
                    // 输入变了但业务字段未变。更新依赖记录，保留原快照、修订号和订阅。
                    result = new Result<>(identity, pack, source.identity(), info, result.trace, previous.value);
                }
                staged.put(name, result);
                return result;
            } catch (IOException | RuntimeException failure) {
                IOException rejected = failure instanceof IOException io ? io
                        : new IOException("控制包内容烘焙失败 " + pack + " / " + name, failure);
                failures.put(name, rejected);
                throw rejected;
            } finally {
                active.remove(name);
            }
        }

        <T> Result<T> restore(PackCache.Slot<T> slot, MethodInfo info) throws IOException {
            var hit = cache.restore(slot, pack, source.identity(), check.inputs, name -> resolve(name).value);
            if (hit == null) return null;
            var result = new Result<>(identity, pack, source.identity(), info, hit.trace(), hit.value());
            restored.add(result);
            return result;
        }

        <T> Result<T> run(MethodInfo info, Work<T> work) throws IOException {
            var input = new PackInputs(source, name -> resolve(name).value);
            try {
                T value = Objects.requireNonNull(work.run(input), "控制包烘焙返回空结果");
                return new Result<>(identity, pack, source.identity(), info, input.snapshot(), value);
            } finally {
                input.close();
            }
        }

        void commit(Iterable<? extends Result<?>> roots) throws IOException {
            // 关闭前一个 ZIP 再重开，不能使用烘焙期间持有的旧目录或旧资源管理器验证自己。
            try (var latest = open(pack)) {
                var verify = new Check(latest, staged);
                for (var root : roots) {
                    if (!verify.valid(root)) throw new IOException("控制包输入已变化 " + pack);
                }
                for (var candidate : staged.values()) {
                    if (!verify.valid(candidate)) throw new IOException("控制包依赖已变化 " + pack);
                }
            }
            for (var entry : staged.entrySet()) {
                if (closed) throw new IOException("控制包队列已关闭");
                if (!restored.contains(entry.getValue())) cache.save(cache.method(entry.getKey()), entry.getValue());
            }
            List<String> replaced = new ArrayList<>();
            synchronized (PackBakes.this) {
                if (closed) throw new IOException("控制包队列已关闭");
                if (staged.isEmpty()) return;
                var entries = published.computeIfAbsent(pack, ignored -> new Published(source.identity(), new LinkedHashMap<>()));
                staged.forEach((name, candidate) -> {
                    var previous = entries.contents.put(name, candidate);
                    if (previous != null && previous.value != candidate.value) replaced.add(name);
                });
            }
            replaced.forEach(name -> changed.accept(pack, name));
        }
    }

    @Override public void close() {
        List<CompletableFuture<?>> tasks;
        synchronized (this) {
            if (closed) return;
            closed = true;
            tasks = List.copyOf(pending);
            pending.clear();
            requests.clear();
            published.clear();
            worker.shutdownNow();
        }
        tasks.forEach(task -> task.completeExceptionally(new IllegalStateException("控制包队列已关闭")));
    }
}

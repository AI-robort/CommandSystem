package org.blackhuhu.commandsystem.subsystem.database.cache;

import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCache.Artifact;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCache.Key;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCache.Published;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheStore;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheStore.Memo;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheType.Entry;
import org.blackhuhu.commandsystem.subsystem.database.cache.ResourceCacheRegistryImpl.Sending;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** 每端一条工作队列。先收齐计划，再按依赖顺序生成、校验、落盘，最后由主线程发布整轮结果。 */
final class CacheBatch {
    private static final Logger LOGGER = LoggerFactory.getLogger(CacheBatch.class);
    private record Origin(Sending rule, String path) {}
    private record Address(boolean local, Key key) {}
    record Product(Key key, ResourceCacheStore store, Memo memo, Published<?> local) {}
    record Snapshot(Map<Key, Published<?>> local, Map<Key, Product> outgoing) {}

    private final Path root;
    private final ResourceCacheRegistryImpl registry;
    private final DataObjectCodec codec;
    private final Map<Origin, Product> previous = new LinkedHashMap<>();
    private final Set<Origin> failed = new HashSet<>();
    private boolean started;

    CacheBatch(Path root, ResourceCacheRegistryImpl registry, DataObjectCodec codec) {
        this.root = root.toAbsolutePath().normalize();
        this.registry = registry;
        this.codec = codec;
    }

    Snapshot run() throws IOException {
        var jobs = new LinkedHashMap<Origin, Job>();
        var index = new HashMap<Address, Job>();
        if (started) previous.forEach((origin, item) -> {
            if (!origin.rule.watchChanges()) add(new Job(origin, item), jobs, index);
        });
        for (String path : CacheFiles.list(root)) {
            for (var rule : registry.senders()) {
                if (started && !rule.watchChanges() || !rule.paths().matcher(path).matches()) continue;
                var origin = new Origin(rule, path);
                var job = new Job(origin, previous.get(origin));
                try {
                    job.prepare();
                    add(job, jobs, index);
                } catch (IOException | RuntimeException error) {
                    job.fail(error);
                    jobs.put(origin, job);
                }
            }
        }
        var next = new LinkedHashMap<Origin, Product>();
        for (var job : jobs.values()) {
            if (!registry.active() || Thread.currentThread().isInterrupted()) throw new IOException("缓存任务已停止");
            try {
                next.put(job.origin, job.execute(index));
                failed.remove(job.origin);
            } catch (IOException | RuntimeException error) {
                job.fail(error);
                if (job.old != null) next.put(job.origin, job.old);
            }
        }
        for (var existing : previous.entrySet()) {
            if (!jobs.containsKey(existing.getKey())) {
                var old = existing.getValue();
                old.store.withdraw(old.memo);
            }
        }
        failed.retainAll(jobs.keySet());
        started = true;
        previous.clear();
        previous.putAll(next);
        var local = new HashMap<Key, Published<?>>();
        var outgoing = new LinkedHashMap<Key, Product>();
        for (var item : next.values()) {
            if (item.local == null) outgoing.put(item.key, item);
            else local.put(item.key, item.local);
        }
        return new Snapshot(Map.copyOf(local), Map.copyOf(outgoing));
    }

    private void add(Job job, Map<Origin, Job> jobs, Map<Address, Job> index) {
        jobs.put(job.origin, job);
        var rule = job.origin.rule;
        var duplicate = index.putIfAbsent(new Address(rule.from() == rule.to(), job.key), job);
        if (duplicate != null) {
            var error = new IOException("缓存实例重复 " + job.key);
            duplicate.fail(error);
            job.fail(error);
        }
    }

    private final class Job {
        final Origin origin;
        final Product old;
        final Map<Key, Artifact> expected = new HashMap<>();
        final Set<Job> dependencies = new HashSet<>();
        CacheFiles files;
        Entry plan;
        Key key;
        Memo memo;
        boolean visiting;
        boolean invalid;
        Product result;

        Job(Origin origin, Product old) {
            this.origin = origin;
            this.old = old;
            if (old != null) key = old.key;
        }

        void fail(Exception error) {
            invalid = true;
            if (failed.add(origin)) LOGGER.warn("资源缓存更新失败 {} / {}", origin.rule.definition(), origin.path, error);
        }

        void prepare() throws IOException {
            memo = origin.rule.store().lookup(origin.path).orElse(null);
            if (memo != null) {
                files = new CacheFiles(root);
                try {
                    plan = files.restore(origin.path, memo.inputs(), expected);
                } catch (IOException | RuntimeException corrupt) {
                    plan = null;
                }
            }
            if (plan == null) {
                memo = null;
                expected.clear();
                files = new CacheFiles(root);
                plan = files.plan(origin.path, origin.rule.task());
            }
            key = new Key(origin.rule.definition().type(), plan.id());
        }

        Product execute(Map<Address, Job> index) throws IOException {
            if (invalid || visiting) throw new IOException("缓存依赖失败或成环 " + origin.path);
            if (result != null) return result;
            if (plan == null) return old;
            visiting = true;
            try {
                for (var dependency : plan.dependencies()) {
                    // 两种交付方向都在本端烘焙。同键优先依赖本地版本，跨端版本只作为源端输入。
                    var child = index.get(new Address(true, dependency));
                    if (child == null) child = index.get(new Address(false, dependency));
                    if (child == null) throw new IOException("缺少缓存依赖 " + dependency);
                    var item = child.execute(index);
                    dependencies.add(child);
                    if (!item.memo.artifact().equals(expected.get(dependency))) memo = null;
                    files.include(dependency, item);
                }
                return result = produce();
            } catch (IOException | RuntimeException failure) {
                fail(failure);
                throw failure;
            } finally {
                visiting = false;
            }
        }

        /** 父任务执行期间子任务的输入也可能发生变化。每次提交只复核一次共享依赖。 */
        boolean valid(Set<Job> checked) throws IOException {
            if (files == null || !checked.add(this)) return true;
            for (var child : dependencies) if (!child.valid(checked)) return false;
            return files.valid();
        }

        Product produce() throws IOException {
            Sending rule = origin.rule;
            var store = rule.store();
            boolean local = rule.from() == rule.to();
            if (memo != null) {
                if (old != null && old.key.equals(key) && old.memo.artifact().equals(memo.artifact())) {
                    return new Product(key, store, memo, old.local);
                }
                if (!local) return new Product(key, store, memo, null);
                try (var stream = store.open(memo.artifact()).orElseThrow()) {
                    var loaded = ResourceCacheRuntime.decode(registry.receiver(rule.definition()), key, memo.artifact(), stream);
                    if (valid(new HashSet<>())) return new Product(key, store, memo, loaded);
                } catch (IOException | RuntimeException unreadable) {
                    LOGGER.debug("磁盘成品无法装载，重新烘焙 {}", key, unreadable);
                }
            }
            int limit = local ? 16 << 20 : Math.min(8 << 20, codec.limits().valueBytes());
            var output = new Buffer(limit);
            rule.task().bake(plan, files, output);
            byte[] bytes = output.bytes.toByteArray();
            var ref = ResourceCacheRuntime.artifact(rule.definition(), bytes);
            var item = local ? ResourceCacheRuntime.decode(registry.receiver(rule.definition()), key, ref,
                    new ByteArrayInputStream(bytes)) : null;
            var written = store.write(origin.path, files.snapshot(codec), stream -> {
                stream.write(bytes);
                if (!valid(new HashSet<>())) throw new IOException("提交时缓存输入已变化 " + origin.path);
            });
            return new Product(key, store, written, item);
        }
    }

    /** 在解码和磁盘提交前限制单件成品的内存占用。 */
    private static final class Buffer extends OutputStream {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final int limit;
        Buffer(int limit) { this.limit = limit; }

        @Override public void write(int value) throws IOException {
            if (bytes.size() >= limit) throw new IOException("缓存成品超限");
            bytes.write(value);
        }

        @Override public void write(byte[] data, int offset, int length) throws IOException {
            if (length > limit - bytes.size()) throw new IOException("缓存成品超限");
            bytes.write(data, offset, length);
        }
    }
}

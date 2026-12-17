package org.blackhuhu.commandsystem.subsystem.database.cache;

import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.subsystem.database.DirtyListeners;

import java.util.*;
import java.util.function.BooleanSupplier;

/** 每份缓存独占的进度源。任务只在实际未命中时加入，订阅方只取得模块名与计数。 */
public final class BakeMonitor {
    public record Snapshot(long cycle, long completed, long total, List<String> modules) {
        public boolean running() { return completed < total; }
    }

    private final DirtyListeners listeners = new DirtyListeners();
    private final Set<Batch> active = new LinkedHashSet<>();
    private final Map<Cache.Baker<?,?>, Batch> warming = new IdentityHashMap<>();
    private long cycle, finished;
    private String lastModule;
    private boolean closed;

    BakeMonitor() {}

    /** 读数和弱订阅同时完成。调用方先置净再读，期间到达的变化留给下一次刷新。 */
    public synchronized Snapshot read(DirtyMarkTransfer dirty) {
        if (!closed) listeners.add(dirty);
        long completed = finished, total = finished;
        var modules = new LinkedHashSet<String>();
        for (var batch : active) {
            completed += batch.completed;
            total += batch.total;
            modules.add(batch.key);
        }
        if (modules.isEmpty() && total > 0) modules.add(lastModule);
        return new Snapshot(cycle, completed, total, List.copyOf(modules));
    }

    /** 登记计划不启动进度，整批命中不会唤醒 HUD。 */
    public Batch batch(String key, int total, BooleanSupplier valid) {
        return new Batch(key, total, valid);
    }

    public final class Batch {
        private final String key;
        private final BooleanSupplier valid;
        private volatile int completed, total;
        private volatile boolean computing;

        private Batch(String key, int total, BooleanSupplier valid) {
            this.key = Objects.requireNonNull(key);
            this.total = total;
            this.valid = Objects.requireNonNull(valid);
        }

        private boolean live() {
            try { return valid.getAsBoolean(); }
            catch (SecurityException | IllegalStateException expired) { return false; }
        }

        public boolean running() { return completed < total && live(); }

        public Optional<Bake.Progress> progress() {
            int count = completed;
            int size = total;
            return computing && count < size && live()
                    ? Optional.of(new Bake.Progress(count, size)) : Optional.empty();
        }

        public void miss() {
            if (computing || !running()) return;
            synchronized (BakeMonitor.this) {
                if (closed || computing || completed >= total) return;
                if (active.isEmpty()) {
                    cycle++;
                    finished = 0;
                }
                computing = true;
                active.add(this);
            }
            listeners.markDirty();
        }

        /** 文件枚举完成后，用实际文件数替换原来的一个枚举占位。 */
        public void fileCount(int count) {
            advance(count - 1, 0);
        }

        public void complete() { advance(0, 1); }

        private void advance(int extra, int done) {
            boolean live = !computing || live();
            synchronized (BakeMonitor.this) {
                total += extra;
                completed += done;
                if (closed || !active.contains(this)) return;
                if (!live) cancel(this);
                else if (completed == total) {
                    active.remove(this);
                    // 同时工作的其他模块尚未结束时，保留本批已完成项，防止分母缩小。
                    finished += total;
                    lastModule = key;
                }
            }
            listeners.markDirty();
        }

        /** 文件来源可能转发到另一文件根。只在本次预热期间关联原烘焙器，不包装或更换缓存键。 */
        public void warm(Cache.Baker<?,?> baker, Runnable work) {
            synchronized (BakeMonitor.this) { warming.put(baker, this); }
            try { work.run(); }
            finally {
                synchronized (BakeMonitor.this) { warming.remove(baker, this); }
            }
        }
    }

    /** 仅由取得实际计算权的缓存请求调用。已属于预热批次的工作由外层确认完成。 */
    Batch computing(String key, Cache.Baker<?,?> baker, BooleanSupplier valid, Batch owner) {
        if (owner == null) {
            synchronized (this) { owner = warming.get(baker); }
        }
        if (owner != null) {
            owner.miss();
            return null;
        }
        var item = batch(key, 1, valid);
        item.miss();
        return item;
    }

    private void cancel(Batch batch) {
        active.remove(batch);
        if (active.isEmpty()) finished = 0;
    }

    /** 存储失效时立即撤下相关任务。有效性检查可能进入宿主锁，必须在进度锁外完成。 */
    public void invalidate() {
        List<Batch> copy;
        synchronized (this) { copy = List.copyOf(active); }
        boolean changed = false;
        for (var batch : copy) {
            if (batch.live()) continue;
            synchronized (this) {
                if (active.contains(batch)) {
                    cancel(batch);
                    changed = true;
                }
            }
        }
        if (changed) listeners.markDirty();
    }

    void close() {
        synchronized (this) {
            closed = true;
            active.clear();
            warming.clear();
            finished = 0;
        }
        listeners.markDirty();
    }
}

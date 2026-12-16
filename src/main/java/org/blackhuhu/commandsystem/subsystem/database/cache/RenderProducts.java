package org.blackhuhu.commandsystem.subsystem.database.cache;

import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.cache.RenderCache;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;
import org.blackhuhu.commandsystem.subsystem.backend.build_config.BuildSession;
import org.blackhuhu.commandsystem.subsystem.backend.build_config.BuildTable;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

/** 一个后端的成品表。不同打开者只共用不可变数据和在途工作，不共用候选或脏标记。 */
public final class RenderProducts<T> implements RenderCache.Provider<T>, AutoCloseable {
    /** 区分授权撤销与普通候选过期。撤销后旧页面也必须退出。 */
    public static final class Revoked extends CancellationException {}

    private final Map<Build.Scope,Group> groups = new EnumMap<>(Build.Scope.class);
    private final Set<DirtyMarkTransfer> marks = Collections.newSetFromMap(new IdentityHashMap<>());
    private final class Group {
        final BuildSession owner;
        final Map<String,Slot> slots = new HashMap<>();
        Group(BuildSession owner) { this.owner = owner; }
    }
    private final class Slot {
        final Group group;
        final Set<View> views = new HashSet<>();
        CompletableFuture<Product> future;
        Slot(Group group) { this.group = group; }
        void invalidate() {
            var old = future;
            future = null;
            if (old != null) retire(old);
            for (var view : List.copyOf(views)) view.dirty.markDirty();
        }
        void retire(CompletableFuture<Product> old) {
            if (!old.cancel(false) && !old.isCompletedExceptionally()) old.join().release();
        }
    }

    private final class Product {
        final String path;
        final T data;
        final Runnable release;
        final BooleanSupplier current;
        int uses = 1;
        Product(String path, T data, Runnable release, BooleanSupplier current) {
            this.path = path;
            this.data = data;
            this.release = release;
            this.current = current;
        }
        void release() { if (--uses == 0) release.run(); }
    }

    private final class Candidate implements RenderCache.Snapshot<T> {
        final Product product;
        final long generation;
        Candidate(Product product, long generation) {
            this.product = product;
            this.generation = generation;
            product.uses++;
        }
        public String path() { return product.path; }
        public T data() { return product.data; }
    }

    private final class View implements RenderCache<T> {
        final Slot slot;
        final DirtyMarkTransfer dirty;
        Candidate candidate, confirmed;
        CompletableFuture<Snapshot<T>> waiting;
        long request;
        boolean closed;
        View(Slot slot, DirtyMarkTransfer dirty) {
            this.slot = slot;
            this.dirty = dirty;
            slot.views.add(this);
        }
        @Override public CompletionStage<Snapshot<T>> read() {
            synchronized (RenderProducts.this) {
                if (closed || !slot.group.owner.live()) return CompletableFuture.failedFuture(new Revoked());
                if (waiting != null) waiting.cancel(false);
                discard(candidate);
                var future = slot.future;
                if (future == null) return CompletableFuture.failedFuture(new NoSuchElementException("渲染入口缺失"));
                long call = ++request, generation = DirtyMarkTransfer.Link.generation(dirty);
                waiting = future.thenApply(product -> {
                    synchronized (RenderProducts.this) {
                        if (closed || request != call || slot.future != future || !slot.group.owner.live()
                                || !product.current.getAsBoolean()) throw new CancellationException();
                        candidate = new Candidate(product, generation);
                        return candidate;
                    }
                });
                return waiting;
            }
        }
        @Override public boolean markCleanIfCurrent(Snapshot<T> item) {
            synchronized (RenderProducts.this) {
                if (candidate == null || candidate != item || closed || !slot.group.owner.live()
                        || slot.future == null || slot.future.isCompletedExceptionally()
                        || slot.future.getNow(null) != candidate.product || !candidate.product.current.getAsBoolean()
                        || !DirtyMarkTransfer.Link.confirm(dirty, candidate.generation)) return false;
                if (confirmed != null) confirmed.product.release();
                confirmed = candidate;
                candidate = null;
                return true;
            }
        }
        @Override public void discard(Snapshot<T> snapshot) {
            synchronized (RenderProducts.this) {
                if (candidate != null && candidate == snapshot) {
                    candidate.product.release();
                    candidate = null;
                }
            }
        }
        @Override public void close() {
            synchronized (RenderProducts.this) {
                if (closed) return;
                closed = true;
                marks.remove(dirty);
                slot.views.remove(this);
                if (waiting != null) waiting.cancel(false);
                waiting = null;
                discard(candidate);
                if (confirmed != null) confirmed.product.release();
                confirmed = null;
            }
        }
    }

    public synchronized void bind(Build.Scope scope, BuildSession owner) {
        Group old = groups.get(scope);
        if (old != null && old.owner == owner) return;
        if (old != null) unbind(scope, old);
        Group group = new Group(owner);
        owner.onClose(() -> unbind(scope, group));
        groups.put(scope, group);
    }

    private synchronized void unbind(Build.Scope scope, Group group) {
        if (!groups.remove(scope, group)) return;
        for (var slot : group.slots.values()) {
            slot.invalidate();
            List.copyOf(slot.views).forEach(View::close);
        }
    }

    @Override public synchronized RenderCache<T> open(Build.Scope scope, String key, DirtyMarkTransfer dirty) {
        BuildTable.key(key);
        var group = groups.get(scope);
        if (group == null || !group.owner.live()) throw new IllegalStateException("渲染来源尚未就绪");
        if (!marks.add(Objects.requireNonNull(dirty))) throw new IllegalArgumentException("重复的渲染标记");
        return new View(group.slots.computeIfAbsent(key, ignored -> new Slot(group)), dirty);
    }

    public synchronized void remove(Build.Scope scope, String key) {
        var group = groups.get(scope);
        if (group != null && group.slots.containsKey(key)) group.slots.get(key).invalidate();
    }

    /** 在主线程提交一个候选。过期计算只能归还自己持有的资源。 */
    public synchronized void prepare(Build.Scope scope, String key, String path, CompletionStage<T> stage,
                                     BooleanSupplier current, Runnable release) {
        var group = groups.get(scope);
        var slot = group.slots.computeIfAbsent(key, ignored -> new Slot(group));
        var old = slot.future;
        var next = new CompletableFuture<Product>();
        slot.future = next;
        if (old != null) slot.retire(old);
        for (var view : List.copyOf(slot.views)) view.dirty.markDirty();
        stage.whenComplete((data,error) -> {
            synchronized (RenderProducts.this) {
                if (error != null || !group.owner.live() || slot.future != next || !current.getAsBoolean()) {
                    next.completeExceptionally(error == null ? new CancellationException() : error);
                    release.run();
                } else next.complete(new Product(path, Objects.requireNonNull(data), release, current));
            }
        });
    }

    @Override public synchronized void close() {
        new EnumMap<>(groups).forEach(this::unbind);
    }
}

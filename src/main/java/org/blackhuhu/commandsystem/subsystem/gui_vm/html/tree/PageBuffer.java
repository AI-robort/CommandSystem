package org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree;

import org.blackhuhu.commandsystem.api.sub_system.html.diff.LoadRequest;
import org.blackhuhu.commandsystem.api.sub_system.html.register.HtmlRegister;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.*;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.update.*;

import java.util.*;
import java.util.concurrent.CancellationException;

/** 只在交接所有权时加锁。文件读取、脚本装载、更新、排布和绘制均在锁外。 */
final class PageBuffer implements RenderTreeBuffer {
    record Input(RenderArea bounds, int x, int y, float tick) {}
    private final HtmlRegister registry;
    private final Runnable onReleased;
    private final java.util.function.Consumer<SimpleRenderRoot> onPublished;
    private final Map<SimpleRenderRoot,Integer> readers = new IdentityHashMap<>();
    // 节点资源属于逻辑身份。发布时转交所有权，上一版归还后才关闭删除项。
    private final Set<AutoCloseable> owned = Collections.newSetFromMap(new IdentityHashMap<>());
    private SimpleRenderRoot current;
    private SimpleRenderRoot.Generation spare;
    private Job active;
    private long sequence;
    private Throwable failure;
    private boolean closed, released;
    private volatile Progress progress = new Progress(0, Phase.IDLE, 0, OptionalLong.empty());

    PageBuffer(HtmlRegister registry, Runnable onReleased) {
        this(registry, onReleased, null);
    }
    PageBuffer(HtmlRegister registry, Runnable onReleased, java.util.function.Consumer<SimpleRenderRoot> onPublished) {
        this.registry = registry;
        this.onReleased = onReleased;
        this.onPublished = onPublished;
    }
    private void phase(Phase phase) { progress = new Progress(sequence, phase, 0, OptionalLong.empty()); }
    @Override public Progress progress() { return progress; }
    @Override public synchronized View acquire() {
        if (closed) throw new IllegalStateException("HTML 页面已关闭");
        var root = current;
        var stage = progress;
        var error = failure;
        if (root != null) readers.merge(root, 1, Integer::sum);
        return new View() {
            boolean returned;
            @Override public Optional<RenderRoot> current() { return Optional.ofNullable(root); }
            @Override public Progress progress() { return stage; }
            @Override public Optional<Throwable> lastError() { return Optional.ofNullable(error); }
            @Override public synchronized void close() {
                if (returned) return;
                returned = true;
                if (root != null) release(root);
            }
        };
    }
    private void release(SimpleRenderRoot root) {
        synchronized (this) {
            if (readers.merge(root, -1, Integer::sum) > 0) return;
            readers.remove(root);
            root.version.retired = true;
            if (!closed) {
                root.version.resetChanges();
                spare = root.version;
            }
        }
        SimpleRenderRoot.Generation.dispose(root.version.retiring);
        finishClose();
    }
    private void finishClose() {
        synchronized (this) {
            if (released || !closed || active != null || !readers.isEmpty()) return;
            released = true;
        }
        SimpleRenderRoot.Generation.dispose(owned);
        onReleased.run();
    }

    @Override public synchronized Optional<Pending> begin() {
        if (closed) throw new IllegalStateException("HTML 页面已关闭");
        if (active != null || readers.size() > 1) return Optional.empty();
        sequence++;
        active = new Job(sequence, current);
        if (current != null) readers.merge(current, 1, Integer::sum);
        phase(Phase.LOADING);
        return Optional.of(active);
    }

    boolean publishReady(RenderArea bounds, boolean stale) {
        Job job;
        synchronized (this) {
            if (closed || progress.phase() != Phase.READY_TO_PUBLISH) return false;
            job = active;
        }
        if (stale || !job.input.bounds().equals(bounds)) {
            job.cancel();
            return false;
        }
        return publishReady();
    }

    @Override public boolean publishReady() {
        SimpleRenderRoot old;
        synchronized (this) {
            if (closed || active == null || active.discarding || progress.phase() != Phase.READY_TO_PUBLISH) return false;
            old = current;
            current = active.root;
            readers.put(current, 1);
            current.version.commit(owned, old);
            if (old == null) spare = active.initialMirror;
            current.reloadForest().select(current);
            active.confirm(true);
            active = null;
            failure = null;
            phase(Phase.IDLE);
        }
        // 先把捕获交给同一身份的新节点，或在被删除的组件释放前投递取消。
        try {
            if (onPublished != null) onPublished.accept(current);
        } finally {
            if (old != null) release(old);
        }
        return true;
    }
    @Override public void close() {
        SimpleRenderRoot old;
        Job ready;
        synchronized (this) {
            if (closed) return;
            closed = true;
            ready = progress.phase() == Phase.READY_TO_PUBLISH ? active : null;
            old = current;
            current = null;
            if (active == null) spare = null;
            phase(Phase.CLOSED);
        }
        if (ready != null) ready.cancel();
        if (old != null) release(old);
        finishClose();
    }

    final class Job implements Pending {
        final long generation;
        final SimpleRenderRoot previous;
        SimpleRenderRoot root;
        private SimpleRenderRoot.Generation initialMirror;
        Input input;
        SimpleReloadForest.Work batch;
        Runnable beforeSeal;
        private boolean handedOff, baseReturned, discarding;

        Job(long generation, SimpleRenderRoot previous) {
            this.generation = generation;
            this.previous = previous;
        }
        @Override public long generation() { return generation; }
        @Override public Optional<RenderRoot> base() { return Optional.ofNullable(previous); }
        @Override public boolean cancelled() {
            synchronized (PageBuffer.this) { return active != this || closed; }
        }
        private void check() { if (cancelled()) throw new CancellationException("HTML 候选已取消"); }
        @Override public SimpleRenderRoot forkRoot() {
            check();
            if (handedOff || previous == null) throw new IllegalStateException("此阶段没有可派生的基准");
            if (root == null) {
                var target = Objects.requireNonNull(spare, "备用树未归还");
                root = target.align(previous, generation);
            }
            return root;
        }
        @Override public void report(long completed, OptionalLong total) {
            synchronized (PageBuffer.this) {
                if (cancelled()) return;
                if (completed < progress.completed() || total.orElse(completed) < completed) throw new IllegalArgumentException("进度无效");
                progress = new Progress(generation, progress.phase(), completed, total);
            }
        }
        @Override public PageUpdate beginUpdate(LoadRequest request) {
            synchronized (PageBuffer.this) {
                check();
                if (handedOff) throw new IllegalStateException("不能重复接管候选");
                if (!(request.root() instanceof SimpleRenderRoot draft) || draft.generation() != generation
                        || draft.host != null || root != null && draft != root || request.reloadBatch().orElse(null) != batch) {
                    throw new IllegalArgumentException("候选归属不符");
                }
                root = draft;
                handedOff = true;
                phase(Phase.UPDATING);
            }
            return new PageUpdate(this, request, registry);
        }
        void layout() {
            synchronized (PageBuffer.this) {
                check();
                if (progress.phase() != Phase.UPDATING) throw new IllegalStateException();
                phase(Phase.LAYOUT);
            }
        }
        void seal() {
            check();
            if (previous == null) {
                initialMirror = new SimpleRenderRoot.Generation(0);
                initialMirror.align(root, 0);
                initialMirror.gate.sealed = true;
                initialMirror.retired = true;
                root.version.resetChanges();
            }
            beforeSeal.run();
            if (initialMirror != null) {
                for (var scope : root.version.scripts) {
                    var mirrored = initialMirror.roots.get(scope.identity());
                    if (mirrored != null) mirrored.luaVersion = scope.luaVersion;
                }
            }
            synchronized (PageBuffer.this) {
                check();
                root.version.gate.sealed = true;
                baseReturned = true;
                phase(Phase.READY_TO_PUBLISH);
            }
            if (previous != null) release(previous);
        }
        void confirm(boolean success) {
            if (batch != null) {
                if (success) batch.forest().complete(batch);
                else batch.forest().retry(batch);
            }
        }
        private void discard(Throwable error) {
            synchronized (PageBuffer.this) {
                if (active != this || discarding) return;
                discarding = true;
                confirm(false);
                if (!closed) {
                    if (error != null) failure = error;
                    phase(error == null ? Phase.IDLE : Phase.FAILED);
                }
            }
            if (root != null) root.version.discard();
            if (previous != null && !baseReturned) release(previous);
            synchronized (PageBuffer.this) { if (active == this) active = null; }
            finishClose();
        }
        @Override public void fail(Throwable cause) { discard(Objects.requireNonNull(cause)); }
        @Override public void cancel() { discard(null); }
    }
}

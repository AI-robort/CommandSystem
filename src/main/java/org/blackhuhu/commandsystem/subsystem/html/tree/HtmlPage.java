package org.blackhuhu.commandsystem.subsystem.html.tree;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import org.blackhuhu.commandsystem.api.gui_vm.MailFrame;
import org.blackhuhu.commandsystem.api.gui_vm.OperationFrame;
import org.blackhuhu.commandsystem.api.subsystem.html.HtmlRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.HtmlRef;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.LuaFunction;
import org.blackhuhu.commandsystem.gui_vm.BackgroundLayer;
import org.blackhuhu.commandsystem.gui_vm.GuiInput;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/** 页面以一个串行更新任务准备下一版。锁只保护输入与交接，不包围文件、组件、排布或绘制。 */
final class HtmlPage implements HtmlRef, BackgroundLayer, GuiInput.Targets {
    private final HtmlRegistry registry;
    private final Map<Long, DataObject> edits = new HashMap<>();
    // 脏项保留到匹配版本成功发布。等待期间再次置脏、取消或编译失败都不提前出队。
    private final Map<Long, Set<String>> dirtyNodes = new HashMap<>();
    private final Set<String> changedInputs = new HashSet<>();
    private boolean rebuild = true;
    private volatile UpdateFrame.State current = new UpdateFrame.State();
    private volatile Throwable error;
    private volatile PageSource source;
    private volatile boolean closed;
    volatile LuaFunction sender;
    private Runnable detach;
    private boolean ready;
    private DataObject input;
    private long revision, processed = -1, published = -1, nextId;
    private int width, height, mouseX, mouseY;
    private Language language;
    private Object hoverGeometry;
    private long hoverLeaf;
    private Set<Long> hovered = Set.of();
    private long retryAt;
    private Job job;
    private int callbacks;
    private Runnable releaseOnReturn;

    HtmlPage(HtmlRegistry registry, DataObject initial) {
        this.registry = registry;
        input = initial;
    }

    synchronized void attach(PageSource source, Runnable detach, boolean ready) {
        if (closed || this.source != null) throw new IllegalStateException("HTML 页面已关闭或已绑定");
        this.source = source;
        this.detach = detach;
        this.ready = ready;
    }

    synchronized void mounted(DataObject reply, Throwable failure) {
        if (closed) return;
        if (failure != null) error = cause(failure);
        else if (reply.get("errorCode").isPresent())
            error = new IllegalStateException("HTML 页面绑定失败 " + reply.get("errorCode").orElseThrow().toJava(String.class));
        else ready = true;
    }

    @Override public boolean isClosed() {
        var files = source;
        return closed || files != null && !files.valid();
    }

    @Override public Optional<View> getView() {
        return isClosed() ? Optional.empty() : Optional.ofNullable(current.view);
    }

    @Override public Optional<Throwable> getLastError() { return Optional.ofNullable(error); }

    @Override public void submit(DataObject data) {
        var snapshot = NodeData.snapshot(Objects.requireNonNull(data));
        synchronized (this) {
            if (isClosed()) throw new IllegalStateException("HTML 页面已关闭");
            var before = input.values();
            var after = snapshot.values();
            var changed = new HashSet<>(before.keySet());
            changed.addAll(after.keySet());
            changed.removeIf(key -> NodeData.same(before.get(key), after.get(key)));
            if (error == null && changed.isEmpty()) return;
            input = snapshot;
            if (current.view == null || error != null || job != null && !job.local || current.loadsInput()) rebuild = true;
            if (!rebuild) {
                changed.removeIf(key -> !current.inputs.reads(key));
                if (changed.isEmpty()) return;
                if (current.inputs.needsStructure(changed)) rebuild = true;
                else changedInputs.addAll(changed);
            }
            revision++;
        }
    }

    @Override public void receiveMail(MailFrame frame) {
        if (!closed && sender == null) sender = frame.getSender();
    }

    synchronized void scriptChanged(long id, String name, PageScript.Bindings origin) {
        if (closed) return;
        var index = current.view == null ? null : current.view.byId.get(id);
        if (index != null && current.view.item(index).compiled().bindings() == origin) {
            dirtyNodes.computeIfAbsent(id, ignored -> new HashSet<>()).add(name);
        } else if (job == null || job.local) {
            return; // 已移除节点的回调不能命中新建的同名节点。
        }
        // 新绑定在首次求值期间也可能收到通知，此时当前候选必须作废。
        revision++;
    }
    synchronized void scriptError(Throwable failure) { if (!closed) error = cause(failure); }

    @Override public void updateHidden(int width, int height) {
        RenderSystem.assertOnRenderThread();
        if (isClosed()) { close(); return; }
        advance(width, height, -1, -1);
    }

    @Override public void render(RenderFrame frame) {
        RenderSystem.assertOnRenderThread();
        if (isClosed()) { close(); return; }
        if (frame.getScreenWidth() <= 0 || frame.getScreenHeight() <= 0) return;
        advance(frame.getScreenWidth(), frame.getScreenHeight(), frame.getMouseX(), frame.getMouseY());
        var view = current.view;
        if (closed) return;
        if (view == null) {
            if (error != null) {
                var font = Minecraft.getInstance().font;
                frame.getGuiGraphics().drawCenteredString(font, Component.translatable("screen.commandsystem.html.invalid"),
                        frame.getScreenWidth() / 2, (frame.getScreenHeight() - font.lineHeight) / 2, 0xffffb9a1);
            }
            return;
        }
        callbacks++;
        try { view.draw(frame); }
        finally { endCallback(); }
    }

    private void advance(int w, int h, int x, int y) {
        PageResources retired = null;
        PageResources retained;
        synchronized (this) {
            if (!ready || closed) return;
            if (width != w || height != h || language != Language.getInstance()) {
                language = Language.getInstance();
                width = w;
                height = h;
                rebuild = true;
                revision++;
            }
            updateHover(current.view, x, y);

            long now = System.nanoTime();
            if (job != null && !job.done && job.compiling && !job.cancelled
                    && (job.generation != revision || !job.fallback && source.changed())) {
                // 旧作用域可能还在等异步结果。只中断本页的等待，不取消扩展持有的共享异步任务。
                job.cancelled = true;
                job.worker.interrupt();
            }
            if (job != null && job.done) {
                var finished = job;
                job = null;
                retired = finished.next.resources;
                if (!finished.cancelled && revision == finished.generation) {
                    if (finished.failure != null) {
                        error = finished.failure;
                        processed = !finished.fallback && current.view != null && !source.isCurrent(current.root)
                                ? published : revision;
                        retryAt = now + TimeUnit.MILLISECONDS.toNanos(300);
                    } else if ((finished.fallback || !source.changed()) && !finished.next.queriesChanged()) {
                        retired = current.resources;
                        current = finished.next;
                        processed = published = revision;
                        if (!finished.local) edits.keySet().retainAll(current.view.byId.keySet());
                        dirtyNodes.clear();
                        changedInputs.clear();
                        rebuild = false;
                        if (!finished.fallback) {
                            error = null;
                            retryAt = 0;
                        }
                    }
                }
            }
            retained = current.resources;
            if (job == null) {
                boolean dirty = source.changed() || current.queriesChanged();
                boolean retry = dirty && now >= retryAt;
                if (processed != revision || retry) {
                    // 文件暂不可用时，仍允许在最后一次成功的文件版本上处理节点写入。
                    boolean fallback = !retry && error != null && current.view != null && !source.isCurrent(current.root);
                    job = new Job(fallback);
                    job.worker.start();
                }
            }
        }
        if (retired != null) retired.releaseExcept(retained);
    }

    /** 绘制与输入共用悬停叶节点。移动或页面几何变化时才重新命中。 */
    private long updateHover(PageView view, int x, int y) {
        var geometry = view == null ? null : view.geometry;
        if (geometry == hoverGeometry && x == mouseX && y == mouseY) return hoverLeaf;
        hoverGeometry = geometry;
        mouseX = x;
        mouseY = y;
        var leaf = view == null ? null : view.hit(x, y);
        hoverLeaf = leaf == null ? 0 : leaf.getInstanceId();
        var next = leaf == null ? Set.<Long>of() : view.hover(leaf);
        if (!next.equals(hovered)) {
            hovered = next;
            revision++;
        }
        return hoverLeaf;
    }

    @Override public synchronized long hover(int x, int y) {
        return closed ? 0 : updateHover(current.view, x, y);
    }

    private static PageNode target(PageView view, long id) {
        if (view == null || id == 0) return null;
        var index = view.byId.get(id);
        if (index == null) return null;
        var area = view.item(index).visible();
        return area.w() > 0 && area.h() > 0 ? view.node(index) : null;
    }

    @Override public boolean present(long id) { return target(current.view, id) != null; }

    @Override public boolean accepts(long id, String operation) {
        for (var node = target(current.view, id); node != null; node = node.parent())
            if (node.getOperations().containsKey(operation)) return true;
        return false;
    }

    @Override public void operate(OperationFrame frame) {
        RenderSystem.assertOnRenderThread();
        if (isClosed()) { close(); return; }
        var view = current.view;
        if (view == null) return;
        callbacks++;
        try {
            if (dispatch(frame, view) && frame instanceof GuiInput.Frame input) input.consume();
        }
        finally { endCallback(); }
    }

    private void endCallback() {
        if (--callbacks == 0 && releaseOnReturn != null) {
            var release = releaseOnReturn;
            releaseOnReturn = null;
            release.run();
        }
    }

    private boolean dispatch(OperationFrame frame, PageView view) {
        var data = frame.getData();
        long leaf = frame instanceof GuiInput.Frame input ? input.target()
                : hover(coordinate(data, "x", mouseX), coordinate(data, "y", mouseY));
        for (var node = target(view, leaf); node != null && !closed; node = node.parent()) {
            if (node.triggerOperation(frame)) return true;
            var instance = node.compiled.component().instance();
            long id = node.getInstanceId();
            DataObject pending;
            synchronized (this) { pending = edits.get(id); }
            var target = new PageNode.Edit(node, pending);
            try {
                boolean consumed = node.operateLayout(frame, target) || instance != null && instance.operate(frame, target);
                var next = target.finish(pending);
                if (next != pending) {
                    synchronized (this) {
                        if (closed || current.view != view) return true;
                        edits.put(id, next);
                        dirtyNodes.computeIfAbsent(id, ignored -> new HashSet<>());
                        revision++;
                    }
                }
                if (consumed) return true;
            } finally {
                target.invalidate();
            }
        }
        return false;
    }

    private static int coordinate(DataObject data, String key, int fallback) {
        return data == null ? fallback : data.get(key).map(v -> v.toJava(Number.class).intValue()).orElse(fallback);
    }

    @Override public void close() {
        Runnable unregister;
        Job pending;
        UpdateFrame.State visible;
        synchronized (this) {
            if (closed) return;
            closed = true;
            unregister = detach;
            detach = null;
            pending = job;
            visible = current;
            current = new UpdateFrame.State();
            hoverGeometry = null;
            hoverLeaf = 0;
            edits.clear();
            dirtyNodes.clear();
            changedInputs.clear();
            input = null;
            job = null;
            if (pending != null && !pending.done) {
                pending.worker.interrupt();
                visible = null; // 由未完成的任务统一归还它正在借用的资源。
            }
            source = null;
            sender = null;
        }
        if (unregister != null) unregister.run();
        if (visible != null) dispose(visible, pending == null ? null : pending.next);
    }

    private void dispose(UpdateFrame.State visible, UpdateFrame.State candidate) {
        if (visible.resources.isEmpty() && (candidate == null || candidate.resources.isEmpty())) return;
        Runnable cleanup = () -> {
            if (candidate != null) candidate.resources.releaseExcept(visible.resources);
            visible.resources.releaseExcept(null);
        };
        if (!RenderSystem.isOnRenderThread()) Minecraft.getInstance().execute(cleanup);
        else if (callbacks != 0) releaseOnReturn = cleanup;
        else cleanup.run();
    }

    private static Throwable cause(Throwable failure) {
        while ((failure instanceof CompletionException || failure instanceof ExecutionException)
                && failure.getCause() != null) failure = failure.getCause();
        return failure;
    }

    private final class Job implements Runnable {
        final UpdateFrame.State before = current;
        final UpdateFrame.State next;
        final PageSource files = source;
        final DataObject data = input;
        final long generation = revision;
        final boolean fallback, local;
        final Map<Long, Set<String>> changes = new HashMap<>();
        final Set<String> inputs = Set.copyOf(changedInputs);
        final UpdateFrame update;
        final Thread worker = Thread.ofVirtual().name("commandsystem-html-update").unstarted(this);
        volatile boolean compiling;
        boolean done, cancelled;
        Throwable failure;

        Job(boolean fallback) {
            this.fallback = fallback;
            local = !rebuild && before.view != null && !before.queriesChanged()
                    && (fallback || files.isCurrent(before.root) && !files.changed());
            next = local ? new UpdateFrame.State(before) : new UpdateFrame.State();
            Map<Long, DataObject> writes;
            if (local) {
                writes = new HashMap<>();
                dirtyNodes.forEach((id, keys) -> {
                    changes.put(id, new HashSet<>(keys));
                    if (edits.containsKey(id)) writes.put(id, edits.get(id));
                });
            } else writes = Map.copyOf(edits);
            update = new UpdateFrame(HtmlPage.this, files, registry, before, next, width, height,
                    writes, hovered, () -> ++nextId);
        }

        @Override public void run() {
            try {
                var root = local || fallback ? before.root : files.read();
                compiling = true;
                if (local) update.patch(changes, inputs, data);
                else update.compile(root, data);
            } catch (Throwable problem) {
                failure = cause(problem);
            }
            synchronized (HtmlPage.this) {
                done = true;
                if (!closed) return;
            }
            dispose(before, next);
        }
    }
}

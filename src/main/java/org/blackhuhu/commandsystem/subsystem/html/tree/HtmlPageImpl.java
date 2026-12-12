package org.blackhuhu.commandsystem.subsystem.html.tree;

import net.minecraft.client.gui.GuiGraphics;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.file_web.FileWeb;
import org.blackhuhu.commandsystem.api.database.file_web.WebNode;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaCodeLibrary;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.html.HtmlPage;
import org.blackhuhu.commandsystem.api.html.file.ParsedFile;
import org.blackhuhu.commandsystem.api.html.tree.RenderRoot;
import org.blackhuhu.commandsystem.api.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.html.tree.update.ReloadForest;
import org.blackhuhu.commandsystem.api.html.tree.update.ReloadLevel;
import org.blackhuhu.commandsystem.subsystem.html.layout.SimpleLayoutEngine;
import org.blackhuhu.commandsystem.subsystem.html.tree.render.SimpleRenderFrame;
import org.blackhuhu.commandsystem.subsystem.html.tree.render.SimpleTreeRenderer;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

final class HtmlPageImpl extends HtmlInput implements HtmlPage {
    private final HtmlModule module;
    final RenderContext context;
    private final FileWeb files;
    private final WebNode<ParsedFile> entry;
    final Supplier<LuaCodeLibrary> library;
    private final SimpleRenderRoot tree;
    private final SimpleTreeRenderer renderer = new SimpleTreeRenderer();
    private final DirtyMarkTransfer fileDirty = new DirtyMarkTransfer();
    private final DirtyMarkTransfer structureDirty = new DirtyMarkTransfer();
    private final DirtyMarkTransfer dataDirty = new DirtyMarkTransfer();
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile boolean active = true;
    private final Object submission = new Object();
    private DataObject submitted;
    private volatile Throwable error;
    private volatile boolean published;
    long structureFrames, dataFrames, layouts;

    HtmlPageImpl(HtmlModule module, RenderContext context, FileWeb files, WebNode<ParsedFile> entry,
                 DataObject data, Supplier<LuaCodeLibrary> library) {
        this.module = module;
        this.context = context;
        this.files = files;
        this.entry = entry;
        this.library = library;
        this.submitted = data;
        tree = new SimpleRenderRoot(module.documents.lock);
        fileDirty.markDirty();
    }

    @Override public void submit(DataObject data) {
        if (closed.get()) throw new IllegalStateException("HTML 层已关闭");
        synchronized (submission) {
            submitted = Objects.requireNonNull(data);
            dataDirty.markDirty();
        }
    }
    @Override public DirtyMarkTransfer dataDirty() { return dataDirty; }
    @Override public DirtyMarkTransfer structureDirty() { return structureDirty; }
    @Override public Optional<RenderRoot> root() {
        return !closed.get() && published ? Optional.of(tree) : Optional.empty();
    }
    @Override public Optional<Throwable> lastError() { return Optional.ofNullable(error); }
    @Override void inputError(Throwable error) { this.error = error; }
    @Override public boolean isActive() { return active && !closed.get(); }
    @Override public void setActive(boolean active) {
        if (!active) clearInput();
        this.active = active;
    }

    @Override public void render(GuiGraphics graphics, int x, int y, float tick) {
        var screen = new RenderArea(0, 0, graphics.guiWidth(), graphics.guiHeight());
        frame(screen, root -> renderer.render(root, new SimpleRenderFrame(graphics, x, y, tick, screen)));
    }

    @Override void inspect(Consumer<RenderRoot> action) {
        var read = tree.treeLock().readLock();
        read.lock();
        try {
            if (!closed.get() && tree.ready()) action.accept(tree);
        } finally {
            read.unlock();
        }
    }

    private boolean pending(RenderArea bounds) {
        return fileDirty.isDirty() || structureDirty.isDirty() || dataDirty.isDirty()
                || scroll.pending() || !tree.reloadForest().isEmpty() || !bounds.equals(tree.box().frame());
    }

    /** 干净帧只拿读锁。禁止读锁升级，排队的写者会阻止新读者进入。
     *  更新后先降级到读锁再绘制，中间没有允许别的更新插队的空隙。 */
    void frame(RenderArea bounds, Consumer<RenderRoot> draw) {
        var lock = tree.treeLock();
        if (lock.isWriteLockedByCurrentThread()) throw new IllegalStateException("更新期间不能开始渲染");
        var read = lock.readLock();
        read.lock();
        try {
            if (closed.get()) return;
            if (lock.getReadHoldCount() == 1 && pending(bounds)) {
                read.unlock();
                lock.writeLock().lock();
                try {
                    if (!closed.get() && pending(bounds)) tree.exclusive(() -> update(bounds));
                } finally {
                    read.lock();
                    lock.writeLock().unlock();
                }
            }
            if (!closed.get() && tree.ready()) draw.accept(tree);
        } finally {
            read.unlock();
        }
    }

    private void update(RenderArea bounds) {
        tree.requireWriter();
        var forest = tree.reloadForest();
        ReloadForest.Batch batch = null;
        boolean file = fileDirty.markClean();
        boolean structure = structureDirty.markClean();
        boolean data;
        DataObject snapshot;
        synchronized (submission) {
            data = dataDirty.markClean();
            snapshot = submitted;
        }
        boolean resize = !bounds.equals(tree.box().frame());
        try {
            var document = file ? module.documents.read(entry, fileDirty) : tree.document;
            structure |= !document.sameStructure(tree.document);
            if (structure) forest.markRoot(tree);
            else if (file || data) {
                var level = file ? ReloadLevel.STYLE : ReloadLevel.VALUE;
                for (var node : tree.nodes()) forest.markNode(tree, node, level);
            }
            batch = forest.begin();
            boolean layout = resize;
            if (batch != null || file || data) {
                var update = new SimpleHtmlDataFrame(this, batch, file, data);
                update.run(tree, document, snapshot);
                layout |= update.layout;
                structure |= update.structure;
            }
            if (layout) tree.layout(new SimpleLayoutEngine(), bounds);
            scroll.apply();
            if (batch != null) forest.complete(batch);
            if (structure) structureFrames++;
            else if (batch != null || file || data) dataFrames++;
            if (layout) layouts++;
            tree.ready = true;
            published = true;
            error = entry.updateError().orElse(null);
        } catch (RuntimeException | Error failure) {
            tree.ready = false;
            error = failure;
            if (batch != null && forest.current(batch)) forest.retry(batch);
            // 未发布的半成品不能被绘制。保留执行期间到达的通知，下次从源快照重试。
            structureDirty.markDirty();
            if (file) fileDirty.markDirty();
            if (data) dataDirty.markDirty();
            if (failure instanceof Error fatal) throw fatal;
        }
    }

    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        module.remove(this);
    }

    void dispose() {
        try {
            clearInput();
            tree.exclusive(tree::retire);
        } finally { files.releaseRoot(entry); }
    }
}

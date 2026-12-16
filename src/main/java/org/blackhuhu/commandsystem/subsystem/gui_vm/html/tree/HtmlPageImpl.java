package org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree;

import net.minecraft.client.gui.GuiGraphics;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.*;
import org.blackhuhu.commandsystem.api.gui_vm.*;
import org.blackhuhu.commandsystem.api.sub_system.file_web.*;
import org.blackhuhu.commandsystem.api.sub_system.html.*;
import org.blackhuhu.commandsystem.api.sub_system.html.error.ErrorContext;
import org.blackhuhu.commandsystem.api.sub_system.html.file.CompiledFile;
import org.blackhuhu.commandsystem.api.sub_system.html.file.ParsedFile;
import org.blackhuhu.commandsystem.api.sub_system.html.file.component.ClientRenderData;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.*;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.page.PageLua;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.update.HtmlLayoutPass;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_code_library.LuaCodePage;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_runtime.LuaRuntime;
import org.blackhuhu.commandsystem.auto_register.html.GuiPageLua;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import org.blackhuhu.commandsystem.subsystem.backend.lua.*;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.HtmlModule;
import org.blackhuhu.commandsystem.util.file_web.FileWebRuntime;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree.render.*;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Predicate;

/** 渲染线程持有前台视图。每页同时最多一个候选，工作池在页面间共享。 */
public final class HtmlPageImpl extends HtmlInput implements HtmlPage, ClientRenderData, RenderLayer.Preparing {
    private static final org.slf4j.Logger LOG = com.mojang.logging.LogUtils.getLogger();
    private static final Executor WORKERS = Executors.newFixedThreadPool(
            Math.clamp(Runtime.getRuntime().availableProcessors() / 2, 2, 4),
            Thread.ofPlatform().daemon().name("HTML-update-", 1).factory());
    private static final SimpleTreeRenderer RENDERER = new SimpleTreeRenderer();
    private static final HtmlLayoutPass LAYOUT = frame ->
            ((SimpleRenderRoot) frame.root()).layout(frame.layoutEngine(), frame.bounds());

    private final HtmlModule module;
    final RenderContext context;
    final PageLua carrier;
    private final DatabaseRegistry database;
    private final FileWebReader web;
    private final String path;
    private final RenderLayerStore store;
    private final PageBuffer buffer;
    private final DisplayRequests display;
    private final DirtyMarkTransfer files = new DirtyMarkTransfer();
    private final DirtyMarkTransfer data = new DirtyMarkTransfer();
    private volatile boolean closed;
    private boolean active = true;
    private LuaSession source;
    LuaRuntime runtime;
    private WebNode<ParsedFile> entry;
    private volatile HtmlDocuments.Asset prepared;
    private final CompletableFuture<Void> initialTree = new CompletableFuture<>();

    @Override public CompletionStage<Void> ready() {
        if (web != null) return CompletableFuture.completedFuture(null);
        if (!initialTree.isDone()) {
            var window = net.minecraft.client.Minecraft.getInstance().getWindow();
            var bounds = new RenderArea(0, 0, window.getGuiScaledWidth(), window.getGuiScaledHeight());
            buffer.begin().ifPresent(p -> schedule((PageBuffer.Job) p, new PageBuffer.Input(bounds, 0, 0, 0)));
        }
        return initialTree.minimalCompletionStage();
    }

    /** 配置入口由后端持有。兼容热更新保留本页、Ref 与双缓冲。 */
    public void prepared(HtmlDocuments.Asset next) {
        if (prepared == next) return;
        prepared = Objects.requireNonNull(next);
        files.markDirty();
    }
    private HtmlDocuments.Graph graph;
    private Map<String,LuaCodePage> publishedCode;
    private Map<String,LuaCodePage> candidateCode;
    private volatile HtmlDocuments.Graph candidate;
    private volatile long retryAt;
    private volatile long attempted;

    public HtmlPageImpl(HtmlModule module, RenderContext context, DatabaseRegistry database,
                        FileWebReader web, String path, RenderLayerStore store) {
        this.module = module;
        this.context = context;
        display = new DisplayRequests(context);
        this.database = database;
        this.web = web;
        this.path = path;
        this.store = store;
        carrier = Objects.requireNonNull(module.pageLua(HtmlRegistry.KEY), "未注册 HTML 页面载体");
        carrier.attach(context);
        buffer = new PageBuffer(module, this::release, this::migrate);
    }

    HtmlModule module() { return module; }
    boolean unchanged(CompiledFile file, LuaCodePage code) {
        if (graph == null) return false;
        var previous = graph.files().get(file.path());
        return previous != null && previous.file() == file && EmbeddedLua.unchanged(publishedCode.get(file.path()), code);
    }
    @Override public int guiVmId() { return display.guiVmId(); }
    @Override public Snapshot snapshot() { return display.snapshot(); }
    @Override public Source openSource() { return display.openSource(); }

    @Override public void submit(DataObject next) {
        if (!store.submit(context, next)) throw new IllegalStateException("HTML 层已解绑");
    }
    @Override public DirtyMarkTransfer dataDirty() { return data; }
    @Override public DirtyMarkTransfer structureDirty() { return files; }
    @Override public RenderTreeBuffer.View acquire() { return buffer.acquire(); }
    @Override public RenderTreeBuffer.Progress progress() { return buffer.progress(); }
    @Override public Optional<Throwable> lastError() {
        try (var view = acquire()) { return view.lastError(); }
    }
    @Override public boolean isActive() { return active && !closed; }
    @Override public void setActive(boolean value) {
        if (!value && active && !closed) clearInput();
        active = value;
    }
    @Override boolean inspect(Predicate<RenderRoot> action) {
        if (closed) return false;
        try (var view = acquire()) {
            var current = view.current();
            return current.isPresent() && action.test(current.get());
        } catch (RuntimeException error) {
            inputError(error);
            return false;
        }
    }
    @Override void inputError(Throwable error) { report("input", error); }
    private void report(String key, Throwable error) {
        var handler = module.errorHandler(key);
        if (handler == null) handler = module.errorHandler(HtmlRegistry.KEY);
        var problem = new ErrorContext() {
            public String key() { return key; }
            public Throwable error() { return error; }
            public RenderNode node() { return null; }
            public Object cargo() { return path; }
            public void report(String message) { LOG.warn("{} {}", message, path, error); }
            public void reload() { files.markDirty(); }
            public void retry() { retryAt = 0; }
            public void fallback(Object value) { if (value instanceof DataObject replacement) submit(replacement); }
        };
        if (handler == null || !handler.handle(problem)) problem.report(key);
    }

    private boolean needsUpdate(SimpleRenderRoot root, RenderArea bounds) {
        if (progress().phase() == RenderTreeBuffer.Phase.FAILED && retryAt > System.nanoTime()
                && attempted == DirtyMarkTransfer.Link.generation(files) && !data.isDirty()) return false;
        if (root == null || files.isDirty() || data.isDirty() || scroll.pending()
                || !root.box().frame().equals(bounds) || !root.reloadForest().isEmpty()) return true;
        root.version.index.pollExternal();
        return !root.reloadForest().isEmpty();
    }

    @Override public void render(GuiGraphics graphics, int x, int y, float tick) {
        if (closed || !context.isOpen()) return;
        var bounds = new RenderArea(0, 0, graphics.guiWidth(), graphics.guiHeight());
        boolean first = graph == null;
        boolean published = buffer.publishReady(bounds, files.isDirty());
        if (published) {
            boolean publishedFiles = graph != candidate;
            graph = candidate;
            publishedCode = candidateCode;
            candidate = null;
            candidateCode = null;
            if (publishedFiles) module.documents.publish(graph);
        } else if (candidate != null && progress().phase() == RenderTreeBuffer.Phase.IDLE) {
            // 窗口尺寸在封存后改变，保留被取消候选尚未发布的文件变化。
            if (candidate != graph) files.markDirty();
            candidate = null;
            candidateCode = null;
        }
        try (var view = acquire()) {
            var root = (SimpleRenderRoot) view.current().orElse(null);
            // 根入口只在首棵可用树发布后触发一次。排布、重绘和循环行都不会重复提交页面指令。
            if (published && first) {
                for (var node : root.nodes()) {
                    var load = node.events().get("onload");
                    if (load != null) load.invoke(Map.of());
                }
            }
            var phase = view.progress().phase();
            if ((phase == RenderTreeBuffer.Phase.IDLE || phase == RenderTreeBuffer.Phase.FAILED)
                    && needsUpdate(root, bounds)) {
                buffer.begin().ifPresent(p -> schedule((PageBuffer.Job) p, new PageBuffer.Input(bounds, x, y, tick)));
            }
            RENDERER.render(new SimpleRenderFrame(graphics, x, y, tick, bounds, view));
        } catch (RuntimeException error) { report("render", error); }
    }

    private void schedule(PageBuffer.Job job, PageBuffer.Input input) {
        try {
            if (source == null) {
                source = LuaSession.open(DatabaseNetwork.clientBackend(), null, context);
                runtime = EmbeddedLua.runtime(source);
            }
            job.input = input;
            data.markClean();
            var submitted = store.read(context, data).orElseThrow();
            attempted = DirtyMarkTransfer.Link.generation(files);
            if (job.previous != null) job.batch = job.previous.reloadForest().capture();
            WORKERS.execute(() -> build(job, submitted));
        } catch (RuntimeException failure) { failed(job, failure); }
    }

    private void build(PageBuffer.Job job, DataObject submitted) {
        try {
            if (job.cancelled()) throw new CancellationException();
            var asset = prepared;
            long generation = DirtyMarkTransfer.Link.generation(files);
            boolean refresh = graph == null || files.isDirty() || job.previous == null;
            if (entry != null && refresh) {
                try { web.read(entry, files).toCompletableFuture().join(); }
                catch (CompletionException failure) {
                    if (!(failure.getCause() instanceof FileWebRuntime.RootReplacedException)) throw failure;
                    // 编辑器以临时文件覆盖主文件时只换文件网节点，前台渲染树和页面实例继续使用。
                    web.releaseRoot(entry, files);
                    entry = null;
                }
            }
            if (asset == null && entry == null && !job.cancelled())
                entry = web.retainRoot(path, ParsedFile.class, files).toCompletableFuture().join();
            if (job.cancelled()) throw new CancellationException();
            job.report(1, OptionalLong.of(3));
            var documents = !refresh ? graph : asset != null ? asset.graph() : module.documents.read(module, entry, files);
            job.report(2, OptionalLong.of(3));
            var scripts = new EmbeddedLua.Batch(runtime);
            var code = refresh ? EmbeddedLua.boundary(runtime, () -> {
                if (job.cancelled()) throw new CancellationException();
                var pages = documents.load(scripts, asset == null ? files : asset.mark());
                var main = documents.main().file();
                if (job.previous == null) {
                    var lua = carrier.bind(main, pages.get(main.path()), null);
                    job.root = (SimpleRenderRoot) main.mainTemplate().newRoot(job.generation, lua, main.cssLists());
                }
                return pages;
            }) : publishedCode;
            if (job.previous != null) job.forkRoot();
            job.report(3, OptionalLong.of(3));
            var diff = new SimpleDiff(this, job, documents, code, submitted);
            diff.prepare(refresh);
            var frame = job.beginUpdate(new SimpleDiff.Request(job.root, submitted, Optional.ofNullable(job.batch), documents));
            diff.update(frame);
            job.beforeSeal = () -> {
                if (job.cancelled() || !context.isOpen() || !refresh && files.isDirty()) throw new CancellationException();
                if (!refresh && job.root.version.scripts.isEmpty()) return;
                EmbeddedLua.boundary(runtime, () -> {
                    if (job.cancelled() || !context.isOpen() || (asset == null ? !database.markCleanIfCurrent(files)
                            : asset != prepared || !DirtyMarkTransfer.Link.confirm(files, generation))) {
                        throw new CancellationException();
                    }
                    scripts.publish();
                    for (var scope : job.root.version.scripts) {
                        if (!job.root.version.roots.containsKey(scope.identity())) continue;
                        if (scope.lua() instanceof GuiPageLua.Binding binding) {
                            long before = binding.valueStamp();
                            binding.commit();
                            if (scope.luaVersion == before) scope.luaVersion = binding.valueStamp();
                        }
                    }
                    return null;
                });
            };
            candidate = documents;
            candidateCode = code;
            if (!frame.needsLayout()) scroll.apply(job.root);
            frame.complete().ifPresent(layout -> {
                LAYOUT.layout(layout);
                scroll.apply(job.root);
                layout.complete();
            });
            initialTree.complete(null);
        } catch (Throwable error) { failed(job, error); }
    }

    private void failed(PageBuffer.Job job, Throwable error) {
        candidate = null;
        candidateCode = null;
        while (error instanceof CompletionException && error.getCause() != null) error = error.getCause();
        initialTree.completeExceptionally(error);
        if (job.cancelled() || error instanceof CancellationException) {
            if (!closed) files.markDirty();
            job.cancel();
            return;
        }
        retryAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        files.markDirty();
        attempted = DirtyMarkTransfer.Link.generation(files);
        job.fail(error);
        report("update", error);
    }
    @Override public void close() {
        if (closed) return;
        clearInput();
        closed = true;
        initialTree.cancel(false);
        module.detach(context, this);
        store.detach(context);
        display.close();
        buffer.close();
    }
    private void release() {
        try { carrier.detach(); }
        finally {
            if (source != null) source.close();
            if (entry != null) {
                try { web.releaseRoot(entry, files); }
                catch (IllegalStateException | SecurityException expired) { /* 已切换文件根 */ }
            }
        }
    }
}

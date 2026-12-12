package org.blackhuhu.commandsystem.subsystem.html.tree;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaRef;
import org.blackhuhu.commandsystem.api.html.css.CssRuleList;
import org.blackhuhu.commandsystem.api.html.file.scope.CompiledTree;
import org.blackhuhu.commandsystem.api.html.tree.*;
import org.blackhuhu.commandsystem.api.html.tree.box.*;
import org.blackhuhu.commandsystem.subsystem.html.css.SimpleCssIdentity;
import org.blackhuhu.commandsystem.subsystem.html.layout.SimpleLayoutEngine;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/** 入口、组件、循环行和插槽各有独立的根，只有页面入口持有帧队列。 */
final class SimpleRenderRoot implements RenderRoot {
    private final SimpleRenderNode host;
    private final ReentrantReadWriteLock lock;
    private final SimpleReloadForest forest;
    private final Seam seam = new Seam();
    final Container container = new Container();
    final SimpleCssIdentity identity = new SimpleCssIdentity("", "", Set.of(), this::requireWriter);
    HtmlDocuments.Document document;
    CompiledTree template;
    DataObject data;
    Object rowKey;
    Map<String, DataValue> parameters = Map.of();
    LuaRef script;
    boolean ownsScript;
    boolean ready;
    private boolean closed;
    private boolean updating;
    List<RenderNode> nodes = List.of();
    List<RenderRoot> roots = List.of();
    Projection slot;

    void exclusive(Runnable action) {
        if (!lock.isWriteLockedByCurrentThread() || updating) throw new IllegalStateException("非法更新边界");
        updating = true;
        try { action.run(); } finally { updating = false; }
    }

    record Projection(SimpleRenderRoot source, CompiledTree content, DataObject data) {}

    SimpleRenderRoot(ReentrantReadWriteLock lock) {
        this.lock = lock;
        host = null;
        forest = new SimpleReloadForest(this);
    }

    SimpleRenderRoot(SimpleRenderNode host) {
        this.host = host;
        lock = host.root.lock;
        forest = host.root.forest;
    }

    void requireWriter() {
        if (!lock.isWriteLockedByCurrentThread() || lock.getReadHoldCount() != 0
                || !((SimpleRenderRoot) forest.root()).updating) {
            throw new IllegalStateException("只能在暂停绘制的更新帧中修改渲染树");
        }
    }

    void retire() {
        requireWriter();
        if (closed) return;
        closed = true;
        ready = false;
        for (var node : nodes) ((SimpleRenderNode) node).retire();
        releaseScript();
    }

    void releaseScript() {
        if (ownsScript && script != null) script.close();
        script = null;
        ownsScript = false;
    }

    void layout(SimpleLayoutEngine engine, RenderArea bounds) {
        requireWriter();
        seam.setFrame(bounds);
        engine.layout(container, new RenderArea(0, 0, bounds.w(), bounds.h()));
        for (RenderRoot child : roots) {
            RenderArea area = child.box().frame();
            ((SimpleRenderRoot) child).layout(engine, area == null ? new RenderArea(0, 0, 0, 0) : area);
        }
    }

    boolean closed() { return closed; }
    SimpleRenderRoot ownerRoot() { return host == null ? null : host.root; }
    @Override public ReentrantReadWriteLock treeLock() { return lock; }
    @Override public SimpleReloadForest reloadForest() { return forest; }
    @Override public CompiledTree template() { return template; }
    @Override public LuaRef luaRef() { return script; }
    @Override public List<CssRuleList> cssLists() { return document.styles(); }
    @Override public RenderBox box() { return seam; }
    @Override public ChildBoxes childBoxes() { return container; }
    @Override public List<RenderNode> nodes() { return nodes; }
    @Override public List<RenderRoot> rootList() { return roots; }
    @Override public boolean ready() { return ready && (host == null || ownerRoot().ready()); }

    private final class Seam implements SimpleLayoutEngine.Slot {
        private RenderArea frame;
        @Override public RenderBox parent() { return host; }
        @Override public RenderArea frame() { return frame; }
        @Override public Map<String, String> values() {
            if (host == null) return Map.of();
            String height = host.values().get("row-height");
            if (height != null) return Map.of("height", height);
            boolean loop = host.attrs().containsKey("for") || host.attrs().containsKey("for:");
            return loop ? Map.of("height", "12px") : Map.of();
        }
        @Override public void setFrame(RenderArea area) { requireWriter(); frame = area; }
    }

    final class Container implements SimpleLayoutEngine.Target {
        boolean closed() { return SimpleRenderRoot.this.closed; }
        private RenderArea frame, window, canvas;
        @Override public RenderArea frame() { return frame; }
        @Override public RenderArea window() { return window; }
        @Override public RenderArea canvas() { return canvas; }
        @Override public RenderBox parent() { return seam; }
        @Override public Map<String, String> values() { return Map.of(); }
        @Override public List<RenderNode> children() { return nodes; }
        @Override public void layout(RenderArea frame, RenderArea window, RenderArea canvas) {
            requireWriter();
            this.frame = frame;
            this.window = window;
            this.canvas = canvas;
        }
    }
}

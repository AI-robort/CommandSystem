package org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.sub_system.html.css.*;
import org.blackhuhu.commandsystem.api.sub_system.html.file.CompiledFile;
import org.blackhuhu.commandsystem.api.sub_system.html.file.scope.CompiledTree;
import org.blackhuhu.commandsystem.api.sub_system.html.register.HtmlRegister;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.*;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.*;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.data.NodeWatch;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.page.HtmlLua;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaValueTable;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_notification.NotificationToken;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.Publication;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.css.SimpleCssIdentity;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.layout.SimpleLayoutEngine;

import java.util.*;

/** 版本视图负责父子引用和资源归属。逻辑标识、不可变值与盒子几何可以跨版共用。 */
final class SimpleRenderRoot implements RenderRoot.Draft {
    static final class Token implements RenderRoot.Identity {}
    static final class Gate implements Runnable {
        volatile boolean sealed;
        @Override public void run() { if (sealed) throw new IllegalStateException("候选树已封存"); }
    }
    /** 每页两套独立的父子链接，镜像只回放上一批实际修改的身份。 */
    static final class Generation {
        final BindingIndex index = new BindingIndex();
        long number;
        final Gate gate = new Gate();
        final Map<RenderRoot.Identity, SimpleRenderRoot> roots = new IdentityHashMap<>();
        final Map<RenderNode.Identity, SimpleRenderNode> nodes = new IdentityHashMap<>();
        final Set<Object> changed = new LinkedHashSet<>();
        final Set<Object> structure = new LinkedHashSet<>();
        final Set<RenderRoot.Identity> directories = new LinkedHashSet<>();
        final Set<SimpleRenderRoot> scripts = Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<AutoCloseable> acquired = Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<AutoCloseable> dropped = Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<AutoCloseable> retiring = Collections.newSetFromMap(new IdentityHashMap<>());
        volatile boolean retired;
        int visits, matches, layouts;

        Generation(long number) { this.number = number; }
        void touch(Object key) { gate.run(); changed.add(key); }
        void links(Object key) { touch(key); structure.add(key); }

        static void dispose(Collection<AutoCloseable> resources) {
            for (var owned : resources) {
                try { owned.close(); }
                catch (Exception error) {
                    System.getLogger(Generation.class.getName()).log(System.Logger.Level.WARNING, "HTML 释放失败", error);
                }
            }
            resources.clear();
        }

        void resetChanges() {
            changed.clear();
            structure.clear();
            directories.clear();
        }

        void discard() {
            gate.sealed = true;
            retired = true;
            dispose(acquired);
            dropped.clear();
            scripts.clear();
        }

        void commit(Set<AutoCloseable> owned, SimpleRenderRoot previous) {
            owned.addAll(acquired);
            acquired.clear();
            for (var resource : dropped) if (owned.remove(resource)) {
                if (previous != null) previous.version.retiring.add(resource);
                else retiring.add(resource);
            }
            dropped.clear();
            scripts.clear();
        }

        private SimpleRenderNode mirror(SimpleRenderNode source) {
            var node = nodes.get(source.token);
            if (node == null) {
                var owner = mirror(source.root);
                RenderBox parent = source.parent instanceof SimpleRenderNode p ? mirror(p) : owner.container;
                node = new SimpleRenderNode(owner, parent, source.declaration, source, null);
            }
            return node;
        }

        SimpleRenderRoot mirror(SimpleRenderRoot source) {
            var root = roots.get(source.token);
            if (root == null) root = new SimpleRenderRoot(this, source.host == null ? null : mirror(source.host), source);
            return root;
        }

        List<RenderNode> children(List<RenderNode> source) {
            return source.stream().<RenderNode>map(node -> mirror((SimpleRenderNode) node)).toList();
        }

        // 归还后才会借出另一份缓冲。失败候选也保留变更清单，下一次借出时一起恢复。
        SimpleRenderRoot align(SimpleRenderRoot source, long generation) {
            number = generation;
            gate.sealed = false;
            retired = false;
            visits = matches = layouts = 0;
            changed.addAll(source.version.changed);
            structure.addAll(source.version.structure);
            directories.addAll(source.version.directories);
            var result = mirror(source);
            for (Object id : List.copyOf(changed)) {
                if (id instanceof RenderRoot.Identity) {
                    var root = source.version.roots.get(id);
                    if (root == null) {
                        var removed = roots.remove(id);
                        if (removed != null) index.remove(removed);
                    }
                    else mirror(root).copy(root);
                } else {
                    var node = source.version.nodes.get(id);
                    if (node == null) {
                        var removed = nodes.remove(id);
                        if (removed != null) {
                            index.remove(removed);
                            removed.root.hosts.remove(removed.declaration, removed);
                        }
                    }
                    else mirror(node).copy(node);
                }
            }
            for (Object id : structure) {
                if (id instanceof RenderRoot.Identity) {
                    var root = source.version.roots.get(id);
                    if (root != null) mirror(root).copyLinks(root);
                } else {
                    var node = source.version.nodes.get(id);
                    if (node != null) mirror(node).copyLinks(node);
                }
            }
            for (var id : directories) {
                var root = source.version.roots.get(id);
                if (root != null) mirror(root).copyDirectory(root);
            }
            resetChanges();
            return result;
        }
    }

    final Generation version;
    final SimpleRenderNode host;
    private final Token token;
    private final SimpleReloadForest forest;
    private final Seam seam = new Seam();
    final Container container = new Container();
    final SimpleCssIdentity css;
    final List<NodeWatch> watches = new ArrayList<>();
    final Map<CompiledTree.Node,SimpleRenderNode> hosts = new IdentityHashMap<>();
    private RenderBox hostBox;
    private Stamp stamp;
    Stamp dataStamp;
    private CompiledTree template, parentTemplate;
    private List<CssRuleList> styles = List.of();
    private HtmlLua script;
    DataObject input;
    Stamp inputVersion;
    Map<String, Stamp> fieldVersions = Map.of();
    final Set<SimpleRenderNode> boundaries = new LinkedHashSet<>();
    NotificationToken<LuaValueTable> subscription;
    Map<String, DataValue> local = Map.of();
    Set<String> hidden = Set.of();

    HtmlRegister registry;
    CompiledFile file;
    DataObject data;
    long luaVersion;
    Object rowKey;
    int order;
    List<RenderNode> nodes = List.of();
    List<RenderRoot> roots = List.of();
    record Projection(SimpleRenderRoot source, CompiledTree content, DataObject data) {}
    Projection slot;

    SimpleRenderRoot(long generation, CompiledTree template, HtmlLua lua, List<CssRuleList> styles) {
        this(new Generation(generation), null, null);
        rebind(template, lua, styles, Publication.revision());
    }

    SimpleRenderRoot(Generation generation, SimpleRenderNode host, SimpleRenderRoot previous) {
        this.version = generation;
        this.host = host;
        hostBox = host;
        token = previous == null ? new Token() : previous.token;
        version.roots.put(token, this);
        version.links(token);
        forest = host != null ? host.root.forest : previous != null ? previous.forest : new SimpleReloadForest(this);
        css = new SimpleCssIdentity("", "", Set.of(), generation.gate);
        if (host != null) css.bindParent(host.identity);
        if (previous != null) copy(previous);
    }

    void copy(SimpleRenderRoot source) {
        stamp = source.stamp;
        template = source.template;
        parentTemplate = source.parentTemplate;
        styles = source.styles;
        file = source.file;
        version.index.register(this);
        registry = source.registry;
        data = source.data;
        input = source.input;
        inputVersion = source.inputVersion;
        fieldVersions = source.fieldVersions;
        dataStamp = source.dataStamp;
        luaVersion = source.luaVersion;
        script = source.script;
        subscription = source.subscription;
        local = source.local;
        hidden = source.hidden;
        rowKey = source.rowKey;
        order = source.order;
        slot = source.slot == null ? null : new Projection(version.mirror(source.slot.source), source.slot.content, source.slot.data);
        seam.frame = source.seam.frame;
        container.frame = source.container.frame;
        container.window = source.container.window;
        container.canvas = source.container.canvas;
    }

    void copyLinks(SimpleRenderRoot source) {
        nodes = version.children(source.nodes);
        css.replaceChildren(nodes.stream().map(n -> ((SimpleRenderNode)n).identity).toList());
    }

    void copyDirectory(SimpleRenderRoot source) {
        boundaries.clear();
        for (var node : source.boundaries) boundaries.add(version.mirror(node));
        roots = source.roots.stream().<RenderRoot>map(r -> version.mirror((SimpleRenderRoot) r)).toList();
        watches.clear();
        watches.addAll(source.watches);
    }

    void remove() {
        version.links(token);
        version.index.remove(this);
        version.roots.remove(token);
        if (script != null) version.dropped.add(script);
        for (var node : nodes) ((SimpleRenderNode) node).remove();
    }

    SimpleRenderNode hostFor(CompiledTree.Node declaration) { return Objects.requireNonNull(hosts.get(declaration)); }
    void requireWriter() { version.gate.run(); }
    boolean closed() { return version.retired; }
    @Override public Identity identity() { return token; }
    @Override public long generation() { return version.number; }
    @Override public SimpleReloadForest reloadForest() { return forest; }
    @Override public CompiledTree template() { return template; }
    @Override public CompiledTree parentTemplate() { return parentTemplate; }
    @Override public Stamp templateStamp() { return template.stamp(); }
    @Override public Stamp parentTemplateStamp() { return parentTemplate == null ? new Publication.Revision(0) : parentTemplate.stamp(); }
    @Override public Stamp scopeStamp() { return stamp; }
    @Override public Stamp scopeApplied() { return stamp; }
    @Override public HtmlLua lua() { return script; }
    @Override public List<CssRuleList> cssLists() { return styles; }
    @Override public RenderBox box() { return seam; }
    @Override public ChildBoxes childBoxes() { return container; }
    @Override public List<RenderNode> nodes() { return nodes; }
    @Override public List<RenderRoot> rootList() { return roots; }
    @Override public int order() { return order; }
    @Override public List<NodeWatch> watches() { return List.copyOf(watches); }
    @Override public SimpleRenderNode editNode(RenderNode.Identity id) {
        requireWriter();
        var node = version.nodes.get(id);
        if (node == null || node.root != this) throw new IllegalArgumentException("节点不属于作用域");
        return node;
    }
    @Override public SimpleRenderRoot editChild(RenderRoot.Identity id) {
        requireWriter();
        var child = version.roots.get(id);
        if (child == null || child.host == null || child.host.root != this) throw new IllegalArgumentException("找不到子作用域");
        return child;
    }
    @Override public void bindTemplates(CompiledTree next, CompiledTree parent) {
        version.touch(token);
        template = Objects.requireNonNull(next);
        parentTemplate = parent;
    }
    @Override public void rebind(CompiledTree next, HtmlLua entry, List<CssRuleList> rules, Stamp scopeStamp) {
        requireWriter();
        template = Objects.requireNonNull(next);
        version.touch(token);
        if (script != entry) {
            if (script != null) version.dropped.add(script);
            script = Objects.requireNonNull(entry);
            version.acquired.add(entry);
            version.scripts.add(this);
        }
        styles = List.copyOf(rules);
        stamp = scopeStamp;
    }
    @Override public void bindHost(CssIdentity identity, RenderBox parent) {
        requireWriter();
        hostBox = parent;
        css.bindParent((SimpleCssIdentity) identity);
    }
    @Override public void setFrame(RenderArea frame) { seam.setFrame(frame); }
    @Override public void layout(RenderArea window, RenderArea canvas) { container.layout(seam.frame, window, canvas); }
    void layout(org.blackhuhu.commandsystem.api.sub_system.html.layout.LayoutEngine engine, RenderArea bounds) {
        if (host == null) version.layouts++;
        setFrame(bounds);
        engine.layout(container, new RenderArea(0, 0, bounds.w(), bounds.h()));
        for (RenderRoot child : roots) ((SimpleRenderRoot) child).layout(engine, child.box().frame());
    }
    @Override public void close() { if (!version.gate.sealed) version.discard(); }

    private final class Seam implements SimpleLayoutEngine.Slot {
        private RenderArea frame;
        @Override public RenderBox parent() { return hostBox; }
        @Override public RenderArea frame() { return frame; }
        @Override public Map<String, String> values() {
            if (host == null) return Map.of();
            String height = host.values().get("row-height");
            if (height != null) return Map.of("height", height);
            return host.scopes.size() > 1 ? Map.of("height", "12px") : Map.of();
        }
        @Override public void setFrame(RenderArea area) { requireWriter(); if (!Objects.equals(frame, area)) { version.touch(token); frame = area; } }
    }

    final class Container implements SimpleLayoutEngine.Target {
        private RenderArea frame, window, canvas;
        @Override public RenderArea frame() { return frame; }
        @Override public RenderArea window() { return window; }
        @Override public RenderArea canvas() { return canvas; }
        @Override public RenderBox parent() { return seam; }
        @Override public Map<String, String> values() { return Map.of(); }
        @Override public List<RenderNode> children() { return nodes; }
        @Override public void layout(RenderArea frame, RenderArea window, RenderArea canvas) {
            requireWriter();
            if (Objects.equals(this.frame, frame) && Objects.equals(this.window, window) && Objects.equals(this.canvas, canvas)) return;
            version.touch(token);
            if (!Objects.equals(this.frame, frame)) this.frame = frame;
            if (!Objects.equals(this.window, window)) this.window = window;
            if (!Objects.equals(this.canvas, canvas)) this.canvas = canvas;
        }
    }
}

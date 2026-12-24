package org.blackhuhu.commandsystem.subsystem.html.tree;

import org.blackhuhu.commandsystem.api.subsystem.html.HtmlRegistry;
import org.blackhuhu.commandsystem.api.subsystem.html.file.FileNode;
import org.blackhuhu.commandsystem.api.subsystem.html.file.FileRoot;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.ScopeMethod;
import org.blackhuhu.commandsystem.subsystem.html.file.EmbeddingFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;

/** 每页最多一个更新帧。虚拟线程可以等待作用域结果，不占用客户端绘制线程。 */
final class UpdateFrame {
    private record Key(long parent, String source, String tag, String anchor, String imported, List<String> rows) {
        Key row(String value) {
            var path = new ArrayList<>(rows);
            path.add(value);
            return new Key(parent, source, tag, anchor, imported, List.copyOf(path));
        }
    }
    private record ScopeKey(Key host, String name, String expression) {}
    private record Projection(List<FileNode> content, ScopeData caller, long callerId, Projection outer) {}
    private record Script(FileRoot file, PageScript session) {}

    /** 只包含本次版本需要的缓存。发布后不引用上一版的索引或更新任务。 */
    static final class State {
        final PageResources resources = new PageResources();
        final Map<Key, CompiledNode> nodes = new HashMap<>();
        final Map<ScopeKey, ScopeData.Expansion> scopes = new HashMap<>();
        final Map<FileRoot, StyleSheet> sheets = new IdentityHashMap<>();
        final Map<Long, Script> scripts = new HashMap<>();
        FileRoot root;
        PageView view;
        Map<NodeCompiler.Input, NodeCompiler.Property> properties = Map.of();
    }

    private final HtmlPage page;
    private final PageSource files;
    private final HtmlRegistry registry;
    private final State previous;
    private final State next;
    private final NodeCompiler compiler;
    private final LayoutFrame layout;
    private final Map<Long, DataObject> edits;
    private final Set<Long> hover;
    private final LongSupplier ids;
    private final Set<FileRoot> path = Collections.newSetFromMap(new IdentityHashMap<>());

    UpdateFrame(HtmlPage page, PageSource files, HtmlRegistry registry, State previous, State next, int width, int height,
                Map<Long, DataObject> edits, Set<Long> hover, LongSupplier ids) {
        this.page = page;
        this.files = files;
        this.registry = registry;
        this.previous = previous;
        this.next = next;
        this.edits = edits;
        this.hover = hover;
        this.ids = ids;
        compiler = new NodeCompiler(registry, previous.properties);
        layout = new LayoutFrame(registry, width, height);
    }

    void compile(FileRoot root, DataObject data) throws Exception {
        next.root = root;
        path.add(root);
        children(root.getRoots(), null, null, new ScopeData(null, data, null), 0, null, 0);
        next.properties = compiler.properties;
        next.view = new PageView(layout, previous.view);
    }

    private void children(List<FileNode> files, LayoutFrame.Box parent, StyleSheet.Target selector,
                          ScopeData scope, long owner, Projection projection, int depth) throws Exception {
        if (depth > 256) throw new IllegalArgumentException("HTML 展开层级过深");
        for (int i = 0; i < files.size(); i++) {
            var file = files.get(i);
            var imported = file.getImport().orElse(null);
            String id = file.getAttributes().get("id");
            var key = new Key(parent == null ? 0 : parent.compiled.id(), file.getRoot().getPath(),
                    file.getTag(), id == null || id.isBlank() ? "@" + i : "#" + id,
                    imported == null ? "" : imported.getPath(), List.of());
            var scopes = file.getAttributes().entrySet().stream()
                    .filter(entry -> registry.scopes().declaration(entry.getKey()).isPresent()).toList();
            expand(file, imported, key, scopes, 0, parent, selector, scope, owner, projection, depth);
        }
    }

    private void expand(FileNode file, FileRoot imported, Key key, List<Map.Entry<String, String>> scopes, int index,
                        LayoutFrame.Box parent, StyleSheet.Target selector, ScopeData scope,
                        long owner, Projection projection, int depth) throws Exception {
        if (Thread.interrupted()) throw new InterruptedException();
        if (index < scopes.size()) {
            var attr = scopes.get(index);
            var bindingKey = new ScopeKey(key, attr.getKey(), attr.getValue());
            var old = previous.scopes.get(bindingKey);
            ScopeMethod.Binding binding = old != null && old.file().getAttributes().equals(file.getAttributes())
                    ? old.binding() : registry.scopes().get(attr.getKey()).orElseThrow().create(file, attr.getValue());
            next.resources.add(binding);
            var batch = old != null && old.reusable(file, scope) ? old : scope.expand(file, binding);
            if (next.scopes.putIfAbsent(bindingKey, batch) != null)
                throw new IllegalArgumentException("重复的作用域宿主 " + key.anchor());
            for (var row : batch.rows()) {
                expand(file, imported, key.row(row.key()), scopes, index + 1, parent, selector,
                        new ScopeData(file, row.locals(), scope), owner, projection, depth);
            }
            return;
        }
        if (next.nodes.size() >= 65536) throw new IllegalArgumentException("HTML 展开节点过多");
        if (next.nodes.containsKey(key)) throw new IllegalArgumentException("重复的同级节点 " + key.anchor());
        var old = previous.nodes.get(key);
        long id = old == null ? ids.getAsLong() : old.id();
        var component = old != null && old.file().getAttributes().equals(file.getAttributes())
                ? old.component() : ComponentBinding.create(file, registry);
        next.resources.add(component.instance());
        var literals = NodeCompiler.literals(file, scope);
        var target = StyleSheet.Target.of(file.getTag(), literals, hover.contains(id) ? Set.of("hover") : Set.of(), selector);
        var bindings = bind(owner, file, old);
        var node = compiler.compile(id, file, old, component, parent == null ? null : parent.compiled,
                literals, edits.get(id), sheet(file.getRoot()), target, scope, bindings);
        next.nodes.put(key, node);
        var previousNode = previous.view == null ? null : previous.view.byId.get(id);
        var box = layout.append(parent, node, previousNode);
        if (imported != null) {
            if (!path.add(imported)) throw new IllegalArgumentException("HTML 页面循环展开 " + imported.path());
            try {
                // 导入页接收宿主的显式参数。插槽内容仍然使用调用位置的作用域。
                var parameters = new ScopeData(file, new org.blackhuhu.commandsystem.util.data_object.DataObject(literals), scope);
                children(imported.getRoots(), box, null, parameters, id,
                        new Projection(file.children(), scope, owner, projection), depth + 1);
            } finally {
                path.remove(imported);
            }
        } else if (file.getTag().equals("slot") && projection != null && !projection.content.isEmpty()) {
            children(projection.content, box, null, projection.caller, projection.callerId, projection.outer, depth + 1);
        } else {
            children(file.children(), box, target, scope, owner, projection, depth + 1);
        }
    }

    /** 0 属于页面入口。每处实际导入用自己的稳定宿主 ID，插槽沿用声明者的 ID。 */
    private PageScript.Bindings bind(long owner, FileNode file, CompiledNode old) throws Exception {
        if (file.getLuaBindings().isEmpty()) return null;
        var factories = EmbeddingFactory.of(file);
        if (factories.isEmpty()) return null;
        var script = next.scripts.get(owner);
        if (script == null) {
            var last = previous.scripts.get(owner);
            var root = file.getRoot();
            script = last != null && root == last.file ? last : new Script(root,
                    PageScript.open(page, files, root, last == null ? null : last.session));
            next.resources.add(script.session);
            next.scripts.put(owner, script);
        }
        var binding = old == null ? null : old.bindings();
        if (binding == null || !binding.compatible(script.session, factories))
            binding = script.session.new Bindings(factories);
        next.resources.add(binding);
        return binding;
    }

    private StyleSheet sheet(FileRoot file) throws Exception {
        var sheet = next.sheets.get(file);
        if (sheet == null) {
            sheet = previous.sheets.get(file);
            if (sheet == null) sheet = new StyleSheet(file);
            next.sheets.put(file, sheet);
        }
        return sheet;
    }
}

package org.blackhuhu.commandsystem.subsystem.html.tree;

import org.blackhuhu.commandsystem.api.subsystem.html.HtmlRegistry;
import org.blackhuhu.commandsystem.api.subsystem.html.file.FileNode;
import org.blackhuhu.commandsystem.api.subsystem.html.file.FileRoot;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.ScopeMethod;
import org.blackhuhu.commandsystem.subsystem.html.file.EmbeddingFactory;
import org.blackhuhu.commandsystem.subsystem.html.file.HtmlDocument;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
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

    /** 同一棵树的局部更新只换视图。资源、模板索引和作用域从首次发布起保持只读。 */
    static final class State {
        final PageResources resources;
        final Map<Key, Integer> nodes;
        final Map<ScopeKey, ScopeData.Expansion> scopes;
        final Map<FileRoot, StyleSheet> sheets;
        final Map<Long, Script> scripts;
        final Map<Long, PageScript.Load> loads;
        final Map<Long, Set<Integer>> hoverTargets;
        final InputIndex inputs;
        FileRoot root;
        PageView view;
        Set<Long> hovered = Set.of();
        Map<NodeCompiler.Input, NodeCompiler.Property> properties = Map.of();

        State() {
            resources = new PageResources();
            nodes = new HashMap<>();
            scopes = new HashMap<>();
            sheets = new IdentityHashMap<>();
            scripts = new HashMap<>();
            loads = new HashMap<>();
            hoverTargets = new HashMap<>();
            inputs = new InputIndex();
        }

        State(State base) {
            resources = base.resources;
            nodes = base.nodes;
            scopes = base.scopes;
            sheets = base.sheets;
            scripts = base.scripts;
            loads = base.loads;
            hoverTargets = base.hoverTargets;
            inputs = base.inputs;
            properties = base.properties;
            root = base.root;
        }

        boolean queriesChanged() {
            for (var load : loads.values()) if (load.dirty()) return true;
            return false;
        }

        boolean loadsInput() {
            for (var load : loads.values()) if (load.factory().usesInput()) return true;
            return false;
        }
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
        next.hovered = hover;
        this.ids = ids;
        compiler = new NodeCompiler(registry, previous.properties);
        layout = new LayoutFrame(registry, width, height);
    }

    void compile(FileRoot root, DataObject data) throws Exception {
        next.root = root;
        path.add(root);
        var input = load(0, root, new ScopeData(null, data, null));
        children(root.getRoots(), null, null, input, 0, null, 0);
        next.properties = compiler.properties;
        next.view = new PageView(layout, previous.view, compiler.visits);
    }

    /** 编译顺序按树的前序下标。父节点与子节点同时变脏时，子节点只合并一次最新继承值。 */
    void patch(Map<Long, Set<String>> changes, Set<String> inputs, DataObject data) throws Exception {
        var view = previous.view;
        var result = new PageView.Patch(view);
        var pending = new TreeSet<Integer>();
        var literals = new HashSet<Long>();
        previous.inputs.collect(inputs, changes, literals);
        for (var id : literals) pending.add(view.byId.get(id));
        for (long id : changes.keySet()) {
            var index = view.byId.get(id);
            if (index != null) pending.add(index);
        }
        var selectors = new HashSet<Integer>();
        for (long id : previous.hovered) if (!hover.contains(id)) hoverTargets(id, selectors);
        for (long id : hover) if (!previous.hovered.contains(id)) hoverTargets(id, selectors);
        pending.addAll(selectors);
        var reflow = new HashSet<Integer>();
        while (!pending.isEmpty()) {
            if (Thread.interrupted()) throw new InterruptedException();
            int index = pending.pollFirst();
            var item = result.item(index);
            var old = item.compiled();
            var parent = item.parent() < 0 ? null : result.item(item.parent()).compiled();
            var context = selectors.contains(index) ? old.context().hover(hover) : old.context();
            var scope = context.scope().withInput(data);
            if (literals.contains(old.id())) context = context.substitute(old.file(), scope);
            var node = compiler.compile(old.id(), old.file(), old, old.component(), parent, context,
                    edits.getOrDefault(old.id(), old.edits()), old.bindings(), scope, changes.getOrDefault(old.id(), Set.of()));
            if (node == old) continue;
            result.replace(index, node);
            if (!old.sameLayout(node) || node.needsMeasure(old)) reflow.add(index);
            if (item.children().length == 0) continue;
            var keys = new HashSet<>(old.styles().keySet());
            keys.addAll(node.styles().keySet());
            for (var key : keys) {
                if (Objects.equals(old.styles().get(key), node.styles().get(key)) || !compiler.inherited(key)) continue;
                var mask = item.blocked().get(key);
                int child = 0;
                while (child < item.children().length) {
                    if (mask != null) child = mask.nextClearBit(child);
                    if (child < item.children().length) pending.add(item.children()[child++]);
                }
            }
        }
        layout.reflow(result, reflow);
        next.view = result.publish(compiler.visits, layout.placements);
    }

    private void hoverTargets(long id, Set<Integer> selectors) {
        Integer index = previous.view.byId.get(id);
        if (index != null) selectors.add(index);
        selectors.addAll(previous.hoverTargets.getOrDefault(id, Set.of()));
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
            batch.index(next.inputs);
            if (next.scopes.putIfAbsent(bindingKey, batch) != null)
                throw new IllegalArgumentException("重复的作用域宿主 " + key.anchor());
            for (var row : batch.rows()) {
                expand(file, imported, key.row(row.key()), scopes, index + 1, parent, selector,
                        new ScopeData(file, row.locals(), scope, true), owner, projection, depth);
            }
            return;
        }
        if (next.nodes.size() >= 65536) throw new IllegalArgumentException("HTML 展开节点过多");
        if (next.nodes.containsKey(key)) throw new IllegalArgumentException("重复的同级节点 " + key.anchor());
        var oldIndex = previous.nodes.get(key);
        var old = oldIndex == null ? null : previous.view.item(oldIndex).compiled();
        long id = old == null ? ids.getAsLong() : old.id();
        var component = old != null && old.file().getAttributes().equals(file.getAttributes())
                ? old.component() : ComponentBinding.create(file, registry);
        next.resources.add(component.instance());
        var literals = NodeCompiler.literals(file, scope, id, next.inputs);
        var target = StyleSheet.Target.of(id, file.getTag(), literals, hover.contains(id) ? Set.of("hover") : Set.of(), selector);
        var bindings = bind(owner, id, file, old);
        if (bindings != null) bindings.index(next.inputs);
        var sheet = sheet(file.getRoot());
        var context = NodeCompiler.Context.match(literals, scope, sheet, target);
        var node = compiler.compile(id, file, old, component, parent == null ? null : parent.compiled,
                context, edits.get(id), bindings, scope, null);
        var box = layout.append(parent, node, oldIndex == null ? null : previous.view.item(oldIndex));
        next.nodes.put(key, box.index);
        sheet.indexHover(target, box.index, next.hoverTargets);
        if (imported != null) {
            if (!path.add(imported)) throw new IllegalArgumentException("HTML 页面循环展开 " + imported.path());
            try {
                // 导入页接收宿主的显式参数。插槽内容仍然使用调用位置的作用域。
                var parameters = new ScopeData(file, new org.blackhuhu.commandsystem.util.data_object.DataObject(literals), scope);
                children(imported.getRoots(), box, null, load(id, imported, parameters), id,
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

    private ScopeData load(long owner, FileRoot root, ScopeData scope) throws Exception {
        var factory = HtmlDocument.loader(root);
        if (factory == null) return scope;
        var load = script(owner, root).load(factory, scope, previous.loads.get(owner));
        next.loads.put(owner, load);
        return new ScopeData(scope.owner(), load.data(), scope);
    }

    /** 0 属于页面入口。加载函数和普通绑定共用同一文件实例，重复导入各自拥有独立的实例。 */
    private PageScript script(long owner, FileRoot root) throws Exception {
        var script = next.scripts.get(owner);
        if (script == null) {
            var last = previous.scripts.get(owner);
            script = last != null && root == last.file ? last : new Script(root,
                    PageScript.open(page, files, root, last == null ? null : last.session));
            next.resources.add(script.session);
            next.scripts.put(owner, script);
        }
        return script.session;
    }

    private PageScript.Bindings bind(long owner, long id, FileNode file, CompiledNode old) throws Exception {
        if (file.getLuaBindings().isEmpty()) return null;
        var factories = EmbeddingFactory.of(file);
        if (factories.isEmpty()) return null;
        var script = script(owner, file.getRoot());
        var binding = old == null ? null : old.bindings();
        if (binding == null || !binding.compatible(script, factories))
            binding = script.new Bindings(id, factories);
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

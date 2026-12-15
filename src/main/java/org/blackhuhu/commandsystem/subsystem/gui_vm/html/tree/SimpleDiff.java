package org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.sub_system.html.diff.*;
import org.blackhuhu.commandsystem.api.sub_system.html.file.CompiledFile;
import org.blackhuhu.commandsystem.api.sub_system.html.file.scope.CompiledTree;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.*;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.update.*;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_code_library.LuaCodePage;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.auto_register.html.GuiPageLua;
import org.blackhuhu.commandsystem.subsystem.backend.lua.EmbeddedLua;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.Publication;

import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.stream.Collectors;

import static org.blackhuhu.commandsystem.api.sub_system.html.tree.update.ReloadLevel.*;

/** 来源核对阶段生成森林，更新阶段只消费森林及处理目标时暴露的新依赖。 */
final class SimpleDiff implements Diff {
    record Request(SimpleRenderRoot root, DataObject data, Optional<ReloadForest.Batch> reloadBatch,
                   HtmlDocuments.Graph graph) implements LoadRequest {
        public CompiledFile file() { return graph.main().file(); }
        public CompiledFile file(String path) {
            var doc = graph.files().get(path);
            return doc == null ? null : doc.file();
        }
    }

    final HtmlPageImpl page;
    final PageBuffer.Job job;
    final HtmlDocuments.Graph graph;
    private final Map<String,LuaCodePage> code;
    private final DataObject submitted;
    private final LinkedHashMap<Object,ReloadLevel> todo = new LinkedHashMap<>();
    private final Set<SimpleRenderRoot> checked = Collections.newSetFromMap(new IdentityHashMap<>());
    private final List<HtmlUpdateFrame.CssScope> styles = new ArrayList<>();
    private SimpleRenderRoot styled;
    private final TreeEdits edits;
    PageUpdate frame;

    SimpleDiff(HtmlPageImpl page, PageBuffer.Job job, HtmlDocuments.Graph graph,
               Map<String,LuaCodePage> code, DataObject submitted) {
        this.page = page;
        this.job = job;
        this.graph = graph;
        this.code = code;
        this.submitted = submitted;
        edits = new TreeEdits(this);
    }

    SimpleRenderNode previous(SimpleRenderNode node) {
        return job.previous == null ? null : job.previous.version.nodes.get(node.identity());
    }

    /** 首次装载需要主模板。平常只检查收到信号的作用域，读盘后另核对发生换版的文件。 */
    void prepare(boolean refresh) {
        if (job.previous == null) {
            var main = graph.main().file();
            bind(job.root, main, main.mainTemplate(), submitted);
            return;
        }
        if (job.previous.input != submitted || !submitted.stamp().same(job.previous.inputVersion)) check(job.root);
        for (var id : job.batch.sources) check(job.root.version.roots.get(id));
        if (refresh) {
            for (var doc : graph.files().values()) {
                String path = doc.file().path();
                if (page.unchanged(doc.file(), code.get(path))) continue;
                for (var root : job.root.version.index.owners(path)) {
                    var binding = root.lua();
                    if (root.file == doc.file() && binding instanceof GuiPageLua.Binding old
                            && old.matches(doc.file(), code.get(doc.file().path()))) continue;
                    check(root);
                }
            }
        }
        job.batch.freeze();
    }

    /** 恢复祖先的输入上下文。中间节点不做匹配，不求值，不创建组件。 */
    private void check(SimpleRenderRoot root) {
        if (root == null || checked.contains(root)) return;
        var doc = graph.files().get(root.file.path());
        if (doc == null) return; // 已移除的导入由宿主处理
        var next = doc.file();
        var template = root.template();
        if (next != root.file) {
            String key = template.key();
            template = next.template(key.equals(next.path()) ? "" : key.substring(next.path().length() + 2));
            if (template == null) return;
        }
        DataObject input = submitted;
        if (root.host != null) {
            var parent = root.host.root;
            check(parent);
            if (root.host.matchKey().tag().equals("slot") && parent.slot != null
                    && !parent.slot.content().nodes().isEmpty()) parent = parent.slot.source();
            input = parent.data;
            for (var field : root.local.entrySet()) input = input.with(field.getKey(), field.getValue());
            for (String key : root.hidden) input = input.without(key);
        }
        bind(root, next, template, input);
    }

    void bind(SimpleRenderRoot root, CompiledFile file, CompiledTree template, DataObject input) {
        if (job.cancelled()) throw new CancellationException();
        checked.add(root);
        var index = root.version.index;
        var before = root.file;
        var oldData = root.data;
        var oldScript = root.lua();
        var oldTemplate = root.template();
        var script = Objects.requireNonNull(code.get(file.path()), file.path());
        boolean sameInput = root.input != null && root.input.stamp().same(root.inputVersion)
                && (root.input == input || root.input.values().equals(input.values()));
        boolean reuse = oldScript instanceof GuiPageLua.Binding prior && prior.matches(file, script)
                && (sameInput || file.parameterKeys().isEmpty());
        if (before == file && template == oldTemplate && sameInput && reuse
                && root.luaVersion == oldScript.valueStamp()) return;

        root.version.touch(root.identity());
        root.registry = page.module();
        root.input = input;
        root.inputVersion = input.stamp();
        root.file = file;
        if (before == null) index.register(root);
        root.bindTemplates(template, root.host == null ? null : root.host.declaration.content());
        if (sameInput && reuse && root.luaVersion == oldScript.valueStamp()) {
            root.rebind(template, oldScript, file.cssLists(), file.treeStamp());
        } else {
            EmbeddedLua.boundary(page.runtime, () -> {
                if (job.cancelled()) throw new CancellationException();
                var lua = reuse || before == null && oldScript != null ? oldScript : page.carrier.bind(file, script, oldScript);
                root.rebind(template, lua, file.cssLists(), file.treeStamp());
                if (lua instanceof GuiPageLua.Binding binding) {
                    if (root.subscription == null || lua != oldScript) {
                        var forest = root.reloadForest();
                        var identity = root.identity();
                        root.subscription = binding.watch(() -> forest.signal(identity));
                    }
                    root.data = binding.snapshot(input);
                } else root.data = input;
                root.luaVersion = lua.valueStamp();
                return null;
            });
        }
        var versions = new HashMap<String, Stamp>();
        var committed = new HashSet<String>();
        root.data.values().forEach((key, field) -> {
            versions.put(key, field.stamp());
            if (oldData != null && oldData.values().get(key) == field && !field.stamp().same(root.fieldVersions.get(key)))
                committed.add(key);
        });
        root.fieldVersions = Map.copyOf(versions);
        if (oldData == null || !committed.isEmpty() || !oldData.values().equals(root.data.values()))
            root.dataStamp = Publication.revision();
        if (before == null) return;
        if (oldData != root.data || !committed.isEmpty()) index.data(root, oldData, root.data, committed, this::mark);
        if (oldScript != root.lua()) for (var node : index.events(root)) mark(node, VALUE);
        if (before != file && !before.cssLists().equals(file.cssLists()))
            index.styles(root, before.cssLists(), file.cssLists(), this::mark);
        if (template != oldTemplate && frame == null) {
            if (!(template instanceof SimpleHtmlCompiler.Tree tree) || !patch(root, oldTemplate, tree.changes()))
                job.batch.structure(root);
        }
    }

    private boolean patch(SimpleRenderRoot root, CompiledTree previous, SimpleHtmlCompiler.Changes changes) {
        if (changes.reorder || changes.base == null || !changes.base.same(previous.stamp())) return false;
        for (var edit : changes.items) if (!root.hosts.containsKey(edit.old().get())) return false;
        for (var edit : changes.items) {
            var old = edit.old().get();
            var node = root.hosts.remove(old);
            var next = edit.next();
            root.version.touch(node.identity());
            node.declaration = next;
            root.hosts.put(next, node);
            if (!old.data().equals(next.data()) || !old.events().equals(next.events())) mark(node, STYLE);
            if (old.content() != next.content()) {
                for (var child : node.scopes) {
                    child.bindTemplates(child.template(), next.content());
                }
                if (!node.declaration.importPath().isEmpty()) mark(node, STRUCTURE);
            }
        }
        return true;
    }

    void mark(SimpleRenderNode node, ReloadLevel level) {
        if (frame == null) job.batch.mark(node, level);
        else enqueue(node.identity(), level);
    }
    private void enqueue(Object id, ReloadLevel level) {
        todo.merge(id, level, (old, next) -> old.ordinal() < next.ordinal() ? old : next);
    }

    private void collect(ReloadForest.Entry entry) {
        enqueue(entry.node() == null ? entry.owner() : entry.node(), entry.level());
        entry.children().forEach(this::collect);
    }

    @Override public void update(HtmlUpdateFrame update) {
        frame = (PageUpdate) update;
        if (job.previous == null) enqueue(job.root.identity(), STRUCTURE);
        else update.request().reloadBatch().ifPresent(batch -> batch.roots().forEach(this::collect));
        try {
            while (!todo.isEmpty()) {
                if (job.cancelled()) throw new CancellationException();
                var entry = todo.pollFirstEntry();
                Object id = entry.getKey();
                var level = entry.getValue();
                if (id instanceof RenderRoot.Identity) {
                    var root = job.root.version.roots.get(id);
                    if (root != null) edits.reconcile(root);
                } else {
                    var node = job.root.version.nodes.get(id);
                    if (node != null) visit(node, level);
                }
            }
            edits.finish();
            popStyles(true);
        } finally { popStyles(false); }
    }

    private void popStyles(boolean success) {
        for (var scope : styles.reversed()) {
            if (success) scope.complete();
            scope.close();
        }
        styles.clear();
        styled = null;
    }

    private void pushStyles(SimpleRenderRoot owner) {
        if (styled == owner) return;
        popStyles(true);
        var chain = new ArrayDeque<SimpleRenderRoot>();
        for (var scope = owner; scope != null; scope = scope.host == null ? null : scope.host.root) chain.push(scope);
        for (var scope : chain) {
            int index = 0;
            for (var rules : scope.cssLists()) styles.add(frame.pushCss(scope, index++, rules));
        }
        styled = owner;
    }

    private void propagate(List<RenderNode> children, int changed) {
        for (var child : children) {
            var node = (SimpleRenderNode) child;
            if ((node.inheritedMask & changed) != 0) mark(node, VALUE);
        }
    }

    private void visit(SimpleRenderNode node, ReloadLevel level) {
        var root = node.root;
        var old = previous(node);
        check(root);
        // 恢复祖先输入时可能再次命中当前目标，合并到本次操作中。
        var repeated = todo.remove(node.identity());
        if (repeated != null && repeated.ordinal() < level.ordinal()) level = repeated;
        node.setStates(page.states(node));
        if (level != VALUE || old == null || !old.states().equals(node.states())) {
            pushStyles(root);
            frame.cssEngine().apply(node.identity, node.states().stream()
                    .map(s -> s.name().toLowerCase(Locale.ROOT)).collect(Collectors.toSet()));
        }
        var values = node.values();
        frame.layout |= node.sync(old, level == VALUE, frame.partialTick());
        if (old != null && values != node.values()) {
            int changed = HtmlBindings.changedInheritance(values, node.values());
            if (changed != 0) {
                propagate(node.nodes, changed);
                for (var scope : node.scopes) propagate(scope.nodes, changed);
            }
        }
        if (node.declaration.content() != null && (old == null || level == STRUCTURE
                || !node.declaration.importPath().isEmpty() && node.values() != values)) {
            edits.expand(node, old, level == STRUCTURE);
        }
    }
}

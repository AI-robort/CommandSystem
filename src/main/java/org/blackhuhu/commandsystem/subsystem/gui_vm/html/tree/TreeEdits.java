package org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.sub_system.html.css.CssCombinator;
import org.blackhuhu.commandsystem.api.sub_system.html.file.scope.CompiledTree;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.*;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderBox;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.data.NodeWatch;

import java.util.*;

import static org.blackhuhu.commandsystem.api.sub_system.html.tree.update.ReloadLevel.*;

/** 结构目标才进入这里。只在原逻辑父级下匹配直接子项，保留重复键的全部候选。 */
final class TreeEdits {
    private final SimpleDiff diff;
    private final Set<SimpleRenderRoot> order = new LinkedHashSet<>();

    TreeEdits(SimpleDiff diff) { this.diff = diff; }

    void reconcile(SimpleRenderRoot root) {
        root.version.links(root.identity());
        root.nodes = match(root, root.container, root.nodes, root.template().nodes());
        root.css.replaceChildren(root.nodes.stream().map(n -> ((SimpleRenderNode)n).identity).toList());
        reorder(root);
    }

    private void reorder(SimpleRenderRoot root) {
        order.add(root);
        root.version.directories.add(root.identity());
    }

    private static boolean matches(SimpleRenderNode node, CompiledTree.Node declaration) {
        return node.matchKey().equals(declaration.matchKey()) && node.declaration.component() == declaration.component();
    }

    private List<RenderNode> match(SimpleRenderRoot root, RenderBox parent, List<RenderNode> previous,
                                   List<CompiledTree.Node> declarations) {
        root.version.matches += declarations.size();
        List<SimpleRenderNode> old = previous.stream().map(node -> (SimpleRenderNode) node).toList();
        List<SimpleRenderNode> result = new ArrayList<>(Collections.nCopies(declarations.size(), null));
        boolean[] used = new boolean[old.size()];
        int oldHead = 0, oldTail = old.size() - 1, newHead = 0, newTail = declarations.size() - 1;
        Map<NodeKey, Deque<Integer>> middle = null;
        while (newHead <= newTail) {
            while (oldHead <= oldTail && used[oldHead]) oldHead++;
            while (oldHead <= oldTail && used[oldTail]) oldTail--;
            int selected = -1;
            int target = newHead;
            if (oldHead <= oldTail) {
                if (matches(old.get(oldHead), declarations.get(newHead))) selected = oldHead;
                else if (matches(old.get(oldTail), declarations.get(newTail))) { selected = oldTail; target = newTail; }
                else if (matches(old.get(oldHead), declarations.get(newTail))) { selected = oldHead; target = newTail; }
                else if (matches(old.get(oldTail), declarations.get(newHead))) selected = oldTail;
                else {
                    if (middle == null) {
                        middle = new LinkedHashMap<>();
                        for (int index = oldHead; index <= oldTail; index++) middle.computeIfAbsent(old.get(index).matchKey(), ignored -> new ArrayDeque<>()).add(index);
                    }
                    Deque<Integer> candidates = middle.get(declarations.get(newHead).matchKey());
                    while (candidates != null && !candidates.isEmpty()) {
                        int candidate = candidates.removeFirst();
                        if (!used[candidate] && matches(old.get(candidate), declarations.get(newHead))) { selected = candidate; break; }
                    }
                }
            }
            var declaration = declarations.get(target);
            SimpleRenderNode node;
            if (selected < 0) {
                node = new SimpleRenderNode(root, parent, declaration, null, diff.page);
                diff.frame.layout = true;
            } else {
                used[selected] = true;
                node = old.get(selected);
                if (selected != target) diff.frame.layout = true;
            }
            result.set(target, node);
            if (target == newHead) newHead++;
            else newTail--;
        }
        for (int i = 0; i < old.size(); i++) if (!used[i]) {
            old.get(i).remove();
            diff.frame.layout = true;
        }
        boolean reordered = !previous.equals(result) && hasSiblingRules(root);
        for (int i = 0; i < result.size(); i++) {
            var node = result.get(i);
            var next = declarations.get(i);
            var prior = node.declaration;
            boolean added = diff.previous(node) == null;
            if (node.position != i) {
                node.position = i;
                root.version.touch(node.identity());
            }
            if (added || prior != next) {
                root.version.touch(node.identity());
                root.hosts.remove(prior, node);
                root.hosts.put(next, node);
                node.declaration = next;
                if (next.content() == null && prior.content() != null) {
                    for (var scope : node.scopes) scope.remove();
                    root.version.dropped.addAll(node.watchers);
                    node.watchers = List.of();
                    node.scopes = List.of();
                    root.boundaries.remove(node);
                    diff.frame.layout = true;
                }
                if (next.content() != null) root.boundaries.add(node);
                // 队列在整次匹配结束后才执行。父节点先入队，子节点首次求值就能读取继承样式。
                diff.mark(node, STRUCTURE);
                if (added || prior.children() != next.children() || (prior.content() == null) != (next.content() == null)) {
                    root.version.links(node.identity());
                    node.nodes = match(root, node, node.nodes, next.children());
                    node.reconnect();
                }
            } else if (reordered) styleBranch(node);
        }
        return List.copyOf(result);
    }

    private boolean hasSiblingRules(SimpleRenderRoot owner) {
        for (var root = owner; root != null; root = root.host == null ? null : root.host.root) {
            for (var list : root.cssLists()) for (var rule : list.rules()) {
                if (rule.combinators().contains(CssCombinator.ADJACENT_SIBLING)
                        || rule.combinators().contains(CssCombinator.GENERAL_SIBLING)) return true;
            }
        }
        return false;
    }

    private void styleBranch(SimpleRenderNode node) {
        diff.mark(node, STYLE);
        for (var child : node.nodes) styleBranch((SimpleRenderNode) child);
        for (var scope : node.scopes) for (var child : scope.nodes) styleBranch((SimpleRenderNode) child);
    }

    void expand(SimpleRenderNode host, SimpleRenderNode prior, boolean requested) {
        var parent = host.root;
        var declaration = host.declaration;
        var generation = parent.version;
        Map<Object,DataObject> rows = Map.of("single", parent.data);
        boolean sameSource = prior != null && prior.declaration.watchFactories().equals(declaration.watchFactories())
                && prior.root.dataStamp.same(parent.dataStamp) && prior.values().equals(host.values());
        var watches = new ArrayList<NodeWatch>();
        for (var factory : declaration.watchFactories().values()) {
            var old = sameSource ? prior.watchers.get(watches.size()) : null;
            NodeWatch watch;
            if (old != null && !requested && old.applied() != null && old.applied().same(old.source().stamp())) {
                watch = old;
            } else {
                watch = Objects.requireNonNull(factory.create(parent, declaration));
                generation.acquired.add(watch);
                watch.update();
            }
            watches.add(watch);
            if (watch instanceof HtmlScopes.Watch builtIn && !rows.isEmpty()) rows = builtIn.rows;
            else if (Boolean.FALSE.equals(watch.source().payload())) rows = Map.of();
        }
        for (var old : host.watchers) if (!watches.contains(old)) generation.dropped.add(old);
        host.watchers = List.copyOf(watches);
        generation.index.watches(host);
        generation.links(host.identity());
        reorder(parent);
        var remaining = new LinkedHashMap<Object,SimpleRenderRoot>();
        for (var scope : host.scopes) remaining.put(scope.rowKey, scope);
        var scopes = new ArrayList<SimpleRenderRoot>();
        var parentDoc = diff.graph.files().get(parent.file.path());
        for (var item : rows.entrySet()) {
            var doc = parentDoc;
            var local = item.getValue();
            var template = declaration.content();
            var projection = parent.slot;
            var inherited = parent.data;
            var overrides = new HashSet<String>();
            for (var expression : SimpleHtmlCompiler.expressions(declaration).values()) {
                var loop = HtmlBindings.LOOP.matcher(expression.trim());
                if (loop.matches()) {
                    overrides.add(loop.group(1));
                    if (loop.group(2) != null) overrides.add(loop.group(2));
                }
            }
            if (!declaration.importPath().isEmpty()) {
                doc = Objects.requireNonNull(parentDoc.imports().get(declaration.importPath()), "缺少 HTML 导入");
                template = doc.file().mainTemplate();
                projection = new SimpleRenderRoot.Projection(parent, declaration.content(), local);
                for (String parameter : doc.file().parameterKeys()) {
                    String key = parameter.toLowerCase(Locale.ROOT);
                    String binding = host.attrs().get(key + ":");
                    if (binding != null) {
                        var value = HtmlBindings.read(item.getValue(), binding);
                        local = value == null ? local.without(parameter) : local.with(parameter, value);
                        overrides.add(parameter);
                    } else if (host.values().containsKey(key)) {
                        local = local.with(parameter, host.values().get(key));
                        overrides.add(parameter);
                    }
                }
            } else if (host.matchKey().tag().equals("slot") && projection != null && !projection.content().nodes().isEmpty()) {
                doc = diff.graph.files().get(projection.source().file.path());
                template = projection.content();
                local = projection.data();
                inherited = projection.source().data;
                projection = projection.source().slot;
            }
            var child = remaining.remove(item.getKey());
            if (child != null && (!child.file.path().equals(doc.file().path()) || !child.template().key().equals(template.key()))) {
                child.remove();
                child = null;
            }
            boolean added = child == null;
            if (added) child = new SimpleRenderRoot(generation, host, null);
            var priorTemplate = child.template();
            generation.touch(child.identity());
            child.rowKey = item.getKey();
            child.slot = projection;
            var fields = new HashMap<String,DataValue>();
            var hidden = new HashSet<String>();
            for (var entry : local.values().entrySet()) {
                String key = entry.getKey();
                if (overrides.contains(key) || !Objects.equals(entry.getValue(), inherited.values().get(key))) fields.put(key, entry.getValue());
            }
            for (String key : overrides) if (!local.values().containsKey(key)) hidden.add(key);
            child.local = Map.copyOf(fields);
            child.hidden = Set.copyOf(hidden);
            child.bindHost(host.identity, host);
            for (var watch : watches) watch.bindRoot(child);
            diff.bind(child, doc.file(), template, local);
            if (added || priorTemplate != template) reconcile(child);
            scopes.add(child);
        }
        for (var gone : remaining.values()) gone.remove();
        if (!host.scopes.equals(scopes)) diff.frame.layout = true;
        host.scopes = List.copyOf(scopes);
        host.reconnect();
    }

    private static int compare(SimpleRenderNode a, SimpleRenderNode b) {
        var left = a.path();
        var right = b.path();
        for (int i = 0; i < Math.min(left.size(), right.size()); i++) {
            int result = Integer.compare(left.get(i), right.get(i));
            if (result != 0) return result;
        }
        return Integer.compare(left.size(), right.size());
    }

    void finish() {
        for (var root : order) {
            if (!root.version.roots.containsKey(root.identity())) continue;
            var list = new ArrayList<RenderRoot>();
            root.watches.clear();
            for (var host : root.boundaries.stream().sorted(TreeEdits::compare).toList()) {
                root.watches.addAll(host.watchers);
                for (var child : host.scopes) {
                    if (child.order != list.size()) {
                        child.version.touch(child.identity());
                        child.order = list.size();
                    }
                    list.add(child);
                }
            }
            root.roots = List.copyOf(list);
        }
    }
}

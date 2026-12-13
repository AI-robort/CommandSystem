package org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree;

import org.blackhuhu.commandsystem.api.sub_system.html.tree.*;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.update.*;

import java.util.*;

/** 各来源只投递逻辑身份。取走的工作与并发到达的下一批始终分开。 */
final class SimpleReloadForest implements ReloadForest {
    private SimpleRenderRoot root;
    private final Map<Object,Target> pending = new LinkedHashMap<>();
    private final Set<RenderRoot.Identity> signals = new LinkedHashSet<>();
    private Work active;
    private record Target(RenderRoot.Identity owner, RenderNode.Identity node, ReloadLevel level) {
        Object key() { return node == null ? owner : node; }
    }
    private record Item(RenderRoot.Identity owner, RenderNode.Identity node, ReloadLevel level, List<Entry> children) implements Entry {}

    final class Work implements Batch {
        private final Map<Object,Target> targets = new LinkedHashMap<>(pending);
        final Set<RenderRoot.Identity> sources = new LinkedHashSet<>(signals);
        private List<Entry> roots;

        @Override public SimpleReloadForest forest() { return SimpleReloadForest.this; }
        @Override public int size() { return targets.size(); }
        @Override public List<Entry> roots() {
            if (roots == null) throw new IllegalStateException("来源未核对完毕");
            return roots;
        }

        void mark(SimpleRenderNode node, ReloadLevel level) {
            if (roots != null) throw new IllegalStateException("本批已冻结");
            merge(targets, new Target(node.root.identity(), node.identity(), level));
        }
        void structure(SimpleRenderRoot owner) {
            if (roots != null) throw new IllegalStateException("本批已冻结");
            merge(targets, new Target(owner.identity(), null, ReloadLevel.STRUCTURE));
        }
        void freeze() {
            if (roots != null) return;
            var graph = new IdentityHashMap<Object,List<Target>>();
            for (var target : targets.values()) {
                Object ancestor = parent(target.key());
                while (ancestor != null && !targets.containsKey(ancestor)) ancestor = parent(ancestor);
                graph.computeIfAbsent(ancestor, ignored -> new ArrayList<>()).add(target);
            }
            roots = entries(graph, null);
        }
    }

    SimpleReloadForest(SimpleRenderRoot root) { this.root = root; }
    @Override public synchronized RenderRoot root() { return root; }
    @Override public synchronized boolean isEmpty() { return pending.isEmpty() && signals.isEmpty(); }
    @Override public synchronized int size() { return pending.size() + signals.size(); }
    @Override public synchronized boolean updating() { return active != null; }

    synchronized void select(SimpleRenderRoot next) {
        root = next;
        pending.values().removeIf(target -> !live(target));
        signals.removeIf(id -> !root.version.roots.containsKey(id));
    }

    synchronized void signal(RenderRoot.Identity owner) {
        if (!root.closed() && root.version.roots.containsKey(owner)) signals.add(owner);
    }

    private boolean live(Target target) {
        var scope = root.version.roots.get(target.owner);
        if (scope == null || scope.closed()) return false;
        if (target.node == null) return true;
        var node = root.version.nodes.get(target.node);
        return node != null && node.root == scope;
    }
    private void merge(Map<Object,Target> work, Target target) {
        if (live(target)) work.merge(target.key(), target,
                (a,b) -> a.level.ordinal() < b.level.ordinal() ? a : b);
    }
    @Override public synchronized void markRoot(RenderRoot owner) {
        if (owner.reloadForest() != this) throw new IllegalArgumentException("跨页面的更新");
        merge(pending, new Target(owner.identity(), null, ReloadLevel.STRUCTURE));
    }
    @Override public synchronized void markNode(RenderRoot owner, RenderNode node, ReloadLevel level) {
        if (owner.reloadForest() != this || !(node instanceof SimpleRenderNode child) || child.root.identity() != owner.identity())
            throw new IllegalArgumentException("节点归属不符");
        merge(pending, new Target(owner.identity(), node.identity(), Objects.requireNonNull(level)));
    }

    private Object parent(Object key) {
        if (key instanceof RenderRoot.Identity id) {
            var host = root.version.roots.get(id).host;
            return host == null ? null : host.identity();
        }
        var node = root.version.nodes.get(key);
        return node.parent instanceof RenderNode parent ? parent.identity() : node.root.identity();
    }
    private List<Integer> path(Object key) {
        var result = new ArrayList<Integer>();
        while (key != null) {
            result.add(key instanceof RenderRoot.Identity ? root.version.roots.get(key).order : root.version.nodes.get(key).position);
            key = parent(key);
        }
        return result.reversed();
    }
    private List<Entry> entries(Map<Object,List<Target>> graph, Object key) {
        var targets = graph.get(key);
        if (targets == null) return List.of();
        if (targets.size() > 1) {
            Map<Object,List<Integer>> paths = new IdentityHashMap<>();
            for (var t : targets) paths.put(t.key(), path(t.key()));
            targets.sort((a,b) -> {
                var left = paths.get(a.key());
                var right = paths.get(b.key());
                for (int i = 0; i < Math.min(left.size(), right.size()); i++) {
                    int order = Integer.compare(left.get(i), right.get(i));
                    if (order != 0) return order;
                }
                return Integer.compare(left.size(), right.size());
            });
        }
        return targets.stream().<Entry>map(t -> new Item(t.owner, t.node, t.level, entries(graph, t.key()))).toList();
    }

    /** 主线程只交接通知。工作线程核对来源并补入直接依赖，交给更新帧前冻结。 */
    synchronized Work capture() {
        if (active != null) throw new IllegalStateException("尚有批次未确认");
        active = new Work();
        pending.clear();
        signals.clear();
        return active;
    }
    @Override public synchronized Batch begin() {
        if (active != null) throw new IllegalStateException("尚有批次未确认");
        if (isEmpty()) return null;
        var work = capture();
        for (var owner : work.sources) work.structure(root.version.roots.get(owner));
        work.freeze();
        return work;
    }
    @Override public synchronized void complete(Batch batch) {
        if (active == null || active != batch) throw new IllegalStateException("更新批次不匹配");
        active = null;
    }
    @Override public synchronized void retry(Batch batch) {
        if (active == null || active != batch) throw new IllegalStateException("更新批次不匹配");
        active.targets.values().forEach(t -> merge(pending, t));
        signals.addAll(active.sources);
        active = null;
    }
}

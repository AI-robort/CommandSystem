package org.blackhuhu.commandsystem.subsystem.html.tree;

import org.blackhuhu.commandsystem.api.html.tree.RenderNode;
import org.blackhuhu.commandsystem.api.html.tree.RenderRoot;
import org.blackhuhu.commandsystem.api.html.tree.box.RenderBox;
import org.blackhuhu.commandsystem.api.html.tree.update.ReloadForest;
import org.blackhuhu.commandsystem.api.html.tree.update.ReloadLevel;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/** 按对象身份合并的稀疏森林；只沿目标的祖先链定位，不扫描未标记的节点树。 */
public final class SimpleReloadForest implements ReloadForest {
    private final RenderRoot root;
    private final Map<Object, Target> pending = new IdentityHashMap<>();
    private Work active;

    public SimpleReloadForest(RenderRoot root) { this.root = Objects.requireNonNull(root, "root"); }

    @Override public RenderRoot root() { return root; }
    @Override public synchronized boolean isEmpty() { return pending.isEmpty(); }
    @Override public synchronized int size() { return pending.size(); }
    @Override public synchronized boolean updating() { return active != null; }
    synchronized boolean current(Batch batch) { return batch != null && active == batch; }

    @Override public void markRoot(RenderRoot owner) {
        Objects.requireNonNull(owner, "owner");
        mark(new Target(owner, null, ReloadLevel.STRUCTURE));
    }

    @Override public void markNode(RenderRoot owner, RenderNode node, ReloadLevel level) {
        mark(new Target(Objects.requireNonNull(owner, "owner"), Objects.requireNonNull(node, "node"),
                Objects.requireNonNull(level, "level")));
    }

    @Override public Batch begin() {
        requireWriter();
        synchronized (this) {
            if (active != null) throw new IllegalStateException("已有执行中的更新批次");
            List<Branch> branches = new ArrayList<>();
            for (Target target : pending.values()) if (live(target)) branches.add(new Branch(target, path(target)));
            branches.sort((left, right) -> compare(left.path, right.path));
            pending.clear();
            if (branches.isEmpty()) return null;
            List<Branch> roots = new ArrayList<>();
            ArrayDeque<Branch> ancestors = new ArrayDeque<>();
            for (Branch branch : branches) {
                while (!ancestors.isEmpty() && !ancestor(ancestors.peek().path, branch.path)) ancestors.pop();
                if (ancestors.isEmpty()) roots.add(branch);
                else ancestors.peek().children.add(branch);
                ancestors.push(branch);
            }
            active = new Work(this, roots.stream().map(Branch::freeze).toList(),
                    branches.stream().map(branch -> branch.target).toList());
            return active;
        }
    }

    @Override public void complete(Batch batch) {
        requireWriter();
        synchronized (this) { requireBatch(batch); active = null; }
    }

    @Override public void retry(Batch batch) {
        requireWriter();
        synchronized (this) {
            requireBatch(batch);
            for (Target target : active.targets) if (live(target)) merge(target);
            active = null;
        }
    }

    private void mark(Target target) {
        var lock = root.treeLock().readLock();
        lock.lock();
        try {
            if (target.owner instanceof SimpleRenderRoot simple && simple.closed()
                    || target.node instanceof SimpleRenderNode node && node.closed()) return;
            if (target.owner.treeLock() != root.treeLock() || target.owner.reloadForest() != this) {
                throw new IllegalArgumentException("目标不属于当前页面");
            }
            if (target.node != null) {
                RenderBox top = target.node;
                while (top instanceof RenderNode node) top = node.parent();
                if (top != target.owner.childBoxes()) throw new IllegalArgumentException("节点所属作用域不匹配");
            }
            if (!live(target)) return;
            synchronized (this) { merge(target); }
        } finally { lock.unlock(); }
    }

    private void merge(Target target) {
        Object key = target.node == null ? target.owner : target.node;
        Target before = pending.get(key);
        if (before == null || target.level.ordinal() < before.level.ordinal()) pending.put(key, target);
    }

    private boolean live(Target target) {
        if (target.owner instanceof SimpleRenderRoot simple && simple.closed()
                || target.node instanceof SimpleRenderNode node && node.closed()) return false;
        if (target.owner.reloadForest() != this) return false;
        if (target.owner instanceof SimpleRenderRoot simple) {
            while (simple.ownerRoot() != null) simple = simple.ownerRoot();
            if (simple != root) return false;
        }
        return true;
    }

    private void requireWriter() {
        if (root instanceof SimpleRenderRoot simple) simple.requireWriter();
        if (!(root.treeLock() instanceof ReentrantReadWriteLock lock) || !lock.isWriteLockedByCurrentThread()) {
            throw new IllegalStateException("更新批次须在页面更新线程持有树写锁");
        }
    }

    private void requireBatch(Batch batch) {
        if (batch == null || batch != active) throw new IllegalStateException("批次已结束或不属于本森林");
    }

    private List<Integer> path(Target target) {
        List<Integer> result = rootPath(target.owner);
        if (target.node != null) appendNode(result, target.node);
        return result;
    }

    private List<Integer> rootPath(RenderRoot owner) {
        if (owner == root) return new ArrayList<>();
        if (!(owner instanceof SimpleRenderRoot child) || child.ownerRoot() == null) {
            throw new IllegalArgumentException("缺少子作用域挂载关系");
        }
        List<Integer> result = rootPath(child.ownerRoot());
        RenderNode host = (RenderNode) child.box().parent();
        appendNode(result, host);
        result.add(host.children().indexOf(child.box()));
        return result;
    }

    private static void appendNode(List<Integer> path, RenderNode node) {
        ArrayDeque<Integer> indices = new ArrayDeque<>();
        for (RenderNode current = node; current != null; current = current.parent() instanceof RenderNode parent ? parent : null) {
            indices.push(current instanceof SimpleRenderNode simple ? simple.siblingIndex
                    : ((org.blackhuhu.commandsystem.api.html.tree.box.ChildBoxes) current.parent()).children().indexOf(current));
        }
        path.addAll(indices);
    }

    private static int compare(List<Integer> left, List<Integer> right) {
        for (int i = 0; i < Math.min(left.size(), right.size()); i++) {
            int difference = Integer.compare(left.get(i), right.get(i));
            if (difference != 0) return difference;
        }
        return Integer.compare(left.size(), right.size());
    }

    private static boolean ancestor(List<Integer> parent, List<Integer> child) {
        return parent.size() < child.size() && child.subList(0, parent.size()).equals(parent);
    }

    private record Target(RenderRoot owner, RenderNode node, ReloadLevel level) {}
    private record Item(RenderRoot owner, RenderNode node, ReloadLevel level, List<Entry> children) implements Entry {}
    private record Work(ReloadForest forest, List<Entry> roots, List<Target> targets) implements Batch {
        @Override public int size() { return targets.size(); }
    }
    private static final class Branch {
        final Target target;
        final List<Integer> path;
        final List<Branch> children = new ArrayList<>();
        Branch(Target target, List<Integer> path) { this.target = target; this.path = path; }
        Entry freeze() { return new Item(target.owner, target.node, target.level, children.stream().map(Branch::freeze).toList()); }
    }
}

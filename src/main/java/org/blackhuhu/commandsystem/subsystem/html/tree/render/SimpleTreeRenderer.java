package org.blackhuhu.commandsystem.subsystem.html.tree.render;

import org.blackhuhu.commandsystem.api.html.tree.RenderNode;
import org.blackhuhu.commandsystem.api.html.tree.RenderRoot;
import org.blackhuhu.commandsystem.api.html.tree.box.ChildBoxes;
import org.blackhuhu.commandsystem.api.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.html.tree.box.RenderBox;
import org.blackhuhu.commandsystem.api.html.tree.render.RenderFrame;
import org.blackhuhu.commandsystem.api.html.tree.render.RenderSlot;
import org.blackhuhu.commandsystem.api.html.tree.render.RenderStack;
import org.blackhuhu.commandsystem.api.html.tree.render.TreeRenderer;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/** 在宿主持有的页面读锁内，先画本作用域节点，再深度优先进入子 Root。 */
public final class SimpleTreeRenderer implements TreeRenderer {
    @Override public void render(RenderRoot root, RenderFrame frame) {
        Objects.requireNonNull(root, "root");
        Objects.requireNonNull(frame, "frame");
        var lock = root.treeLock();
        if (lock instanceof ReentrantReadWriteLock tree && tree.isWriteLockedByCurrentThread()) {
            throw new IllegalStateException("更新帧中不能嵌套绘制");
        }
        var read = lock.readLock();
        read.lock();
        try {
            if (root.ready()) draw(root, frame);
        } finally { read.unlock(); }
    }

    private void draw(RenderRoot root, RenderFrame frame) {
        RenderStack stack = Objects.requireNonNull(frame.stack(), "stack");
        if (stack.box() != null) throw new IllegalStateException("遍历入口需要空坐标栈");
        RenderArea screen = stack.clip();
        var pending = new ArrayDeque<RootVisit>();
        pending.push(new RootVisit(root, new Origin(0, 0, screen, 0)));
        Set<RenderRoot> roots = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<RenderNode> nodes = Collections.newSetFromMap(new IdentityHashMap<>());
        List<Overlay> overlays = new ArrayList<>();
        try {
            while (!pending.isEmpty()) {
                RootVisit visit = pending.pop();
                if (!roots.add(visit.root)) throw new IllegalStateException("重复或成环的 Root");
                Origin origin = visit.origin;
                stack.reset(origin.clip);
                stack.push(visit.root.box(), origin.x, origin.y);
                if (!stack.visible()) continue;
                RenderArea seam = stack.frame();
                stack.push(visit.root.childBoxes(), seam.x(), seam.y());
                collectOverlay(stack, overlays, origin.depth);
                // 子根只继承宿主节点的画布原点和裁剪区。当前作用域画完前不进入子根。
                List<RenderRoot> children = visit.root.rootList();
                Map<RenderBox, Origin> hosts = new IdentityHashMap<>();
                for (RenderRoot child : children) hosts.put(child.box().parent(), null);
                drawNodes(visit.root.nodes(), frame, nodes, hosts, overlays, origin.depth + 1);
                for (int index = children.size() - 1; index >= 0; index--) {
                    RenderRoot child = children.get(index);
                    Origin host = hosts.get(child.box().parent());
                    if (host != null && RenderGeometry.visible(host.clip) && child.ready()) {
                        pending.push(new RootVisit(child, host));
                    }
                }
                stack.pop();
                stack.pop();
            }
            overlays.sort(Comparator.comparingInt(Overlay::depth).reversed());
            for (Overlay overlay : overlays) {
                stack.reset(overlay.clip);
                frame.draw(overlay.bars, overlay.window, overlay.bars);
            }
        } finally {
            stack.reset(screen);
        }
    }

    private static void drawNodes(List<RenderNode> roots, RenderFrame frame, Set<RenderNode> seen,
                                  Map<RenderBox, Origin> hosts, List<Overlay> overlays, int depth) {
        RenderStack stack = frame.stack();
        var pending = new ArrayDeque<NodeVisit>();
        pushNodes(pending, roots);
        while (!pending.isEmpty()) {
            NodeVisit visit = pending.pop();
            if (visit.exit) {
                stack.pop();
                depth--;
                continue;
            }
            RenderNode node = visit.node;
            if (!seen.add(node)) throw new IllegalStateException("重复或成环的节点");
            if (node.parent() != stack.box()) throw new IllegalStateException("节点父盒与树结构不一致");
            int originX = stack.childOriginX();
            int originY = stack.childOriginY();
            RenderArea area = RenderGeometry.translate(node.frame(), originX, originY);
            if (area == null || !RenderGeometry.visible(RenderGeometry.intersection(area, stack.clip()))) continue;
            var states = node.states();
            for (RenderSlot slot : node.slots()) frame.draw(slot, states, area);
            stack.push(node, originX, originY);
            collectOverlay(stack, overlays, depth);
            if (hosts.containsKey(node)) {
                hosts.put(node, new Origin(stack.childOriginX(), stack.childOriginY(), stack.clip(), depth + 1));
            }
            pending.push(new NodeVisit(node, true));
            depth++;
            if (RenderGeometry.visible(stack.clip())) pushNodes(pending, node.childNodes());
        }
    }

    private static void collectOverlay(RenderStack stack, List<Overlay> overlays, int depth) {
        if (!RenderGeometry.visible(stack.clip()) || !(stack.box() instanceof ChildBoxes box)) return;
        ScrollBars bars = ScrollBars.of(box);
        if (bars != null) overlays.add(new Overlay(bars, stack.window(), stack.clip(), depth));
    }

    private static void pushNodes(ArrayDeque<NodeVisit> pending, List<RenderNode> nodes) {
        for (int index = nodes.size() - 1; index >= 0; index--) pending.push(new NodeVisit(nodes.get(index), false));
    }

    private record RootVisit(RenderRoot root, Origin origin) {}
    private record NodeVisit(RenderNode node, boolean exit) {}
    private record Origin(int x, int y, RenderArea clip, int depth) {}
    private record Overlay(ScrollBars bars, RenderArea window, RenderArea clip, int depth) {}
}

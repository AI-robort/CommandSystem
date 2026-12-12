package org.blackhuhu.commandsystem.subsystem.html.tree;

import org.blackhuhu.commandsystem.api.html.file.scope.CompiledTree;
import org.blackhuhu.commandsystem.api.html.tree.NodeKey;
import org.blackhuhu.commandsystem.api.html.tree.RenderNode;
import org.blackhuhu.commandsystem.api.html.tree.box.RenderBox;

import java.util.*;

/** 沿用原更新帧的双端匹配。重复键按候选顺序逐个消费，只复用同一父节点下的实例。 */
final class SimpleDiff {
    static List<SimpleRenderNode> match(List<RenderNode> previous, List<CompiledTree.Node> declarations, RenderBox parent, SimpleRenderRoot root) {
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
            SimpleRenderNode node = selected < 0 ? new SimpleRenderNode(root, parent, declarations.get(target).matchKey()) : old.get(selected);
            if (selected >= 0) used[selected] = true;
            result.set(target, node);
            if (target == newHead) newHead++;
            else newTail--;
        }
        for (int i = 0; i < old.size(); i++) if (!used[i]) old.get(i).retire();
        return result;
    }

    private static boolean matches(SimpleRenderNode node, CompiledTree.Node declaration) {
        return !node.closed() && node.matchKey().equals(declaration.matchKey());
    }
}

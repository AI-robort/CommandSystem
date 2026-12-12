package org.blackhuhu.commandsystem.subsystem.html.tree;

import org.blackhuhu.commandsystem.api.html.file.scope.CompiledTree;
import org.blackhuhu.commandsystem.api.html.tree.*;
import org.blackhuhu.commandsystem.api.html.tree.box.*;
import org.blackhuhu.commandsystem.api.html.tree.render.RenderSlot;
import org.blackhuhu.commandsystem.subsystem.html.css.SimpleCssIdentity;
import org.blackhuhu.commandsystem.subsystem.html.layout.SimpleLayoutEngine;
import org.blackhuhu.commandsystem.subsystem.html.tree.render.BasicRenders;

import java.util.*;
import java.util.concurrent.locks.ReadWriteLock;

final class SimpleRenderNode implements RenderNode, SimpleLayoutEngine.Target {
    final SimpleRenderRoot root;
    private final RenderBox parent;
    private final NodeKey key;
    final SimpleCssIdentity identity;
    int siblingIndex;
    CompiledTree.Node declaration;
    List<RenderNode> nodes = List.of();
    List<SimpleRenderRoot> scopes = List.of();
    List<RenderBox> boxes = List.of();
    Set<NodeState> states = Set.of();
    private Map<String, String> values = Map.of();
    private List<RenderSlot> slots = List.of();
    private RenderArea frame, window, canvas;
    private boolean closed;

    SimpleRenderNode(SimpleRenderRoot root, RenderBox parent, NodeKey key) {
        this.root = root;
        this.parent = parent;
        this.key = key;
        identity = new SimpleCssIdentity(key.tag(), key.id(), key.classes(), root::requireWriter);
    }

    boolean closed() { return closed; }

    void retire() {
        root.requireWriter();
        if (closed) return;
        closed = true;
        for (var node : nodes) ((SimpleRenderNode) node).retire();
        for (var child : scopes) child.retire();
        if (identity.parent() != null) identity.parent().removeChild(identity);
    }

    boolean publish(Map<String, String> next) {
        root.requireWriter();
        if (values.equals(next)) return false;
        var replacement = BasicRenders.slots(next);
        boolean layout = false;
        for (String key : union(values, next)) {
            if (!Objects.equals(values.get(key), next.get(key)) && switch (key) {
                case "background-color", "background", "color", "border-color", "border-width" -> false;
                default -> true;
            }) {
                layout = true;
                break;
            }
        }
        values = Map.copyOf(next);
        slots = replacement;
        return layout;
    }

    private static Set<String> union(Map<String, String> before, Map<String, String> after) {
        if (before.keySet().equals(after.keySet())) return before.keySet();
        var all = new HashSet<>(before.keySet());
        all.addAll(after.keySet());
        return all;
    }

    @Override public void layout(RenderArea frame, RenderArea window, RenderArea canvas) {
        root.requireWriter();
        this.frame = frame;
        this.window = window;
        this.canvas = canvas;
    }

    @Override public int minWidth(int height) { return BasicRenders.minWidth(slots, height); }
    @Override public int minHeight(int width) { return BasicRenders.minHeight(slots, width); }
    @Override public ReadWriteLock treeLock() { return root.treeLock(); }
    @Override public NodeKey matchKey() { return key; }
    @Override public SimpleCssIdentity cssIdentity() { return identity; }
    @Override public Map<String, String> attrs() { return declaration.data(); }
    @Override public Set<NodeState> states() { return states; }
    @Override public List<RenderBox> children() { return boxes; }
    @Override public List<RenderNode> childNodes() { return nodes; }
    @Override public List<RenderSlot> slots() { return slots; }
    @Override public Map<String, String> events() { return declaration.events(); }
    @Override public RenderArea frame() { return frame; }
    @Override public RenderArea window() { return window; }
    @Override public RenderArea canvas() { return canvas; }
    @Override public RenderBox parent() { return parent; }
    @Override public Map<String, String> values() { return values; }
}

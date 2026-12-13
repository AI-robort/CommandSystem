package org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.sub_system.html.file.scope.*;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.*;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderNode;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.data.*;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

public final class HtmlScopes {
    private HtmlScopes() {}

    public static NodeWatch conditional(String key, String expression, RenderRoot root, CompiledTree.Node host) {
        return new Watch(key, (SimpleRenderRoot) root, host, node ->
                HtmlBindings.enabled(node.root.data, expression) ? Map.of("single", node.root.data) : Map.of());
    }

    public static NodeWatch loop(String key, String expression, RenderRoot root, CompiledTree.Node host) {
        return new Watch(key, (SimpleRenderRoot) root, host, node -> HtmlBindings.rows(node, expression));
    }

    static final class Watch implements NodeWatch {
        private final String key;
        private final SimpleReloadForest forest;
        private final RenderNode.Identity identity;
        private final java.lang.ref.WeakReference<SimpleRenderNode> initial;
        private final Function<SimpleRenderNode, Map<Object, DataObject>> expand;
        private final ValueSource.Snapshot source;
        private Stamp applied;
        Map<Object, DataObject> rows;

        Watch(String key, SimpleRenderRoot root, CompiledTree.Node declaration,
              Function<SimpleRenderNode, Map<Object, DataObject>> expand) {
            var host = root.hostFor(declaration);
            initial = new java.lang.ref.WeakReference<>(host);
            identity = host.identity();
            forest = root.reloadForest();
            this.key = key + "@" + host.token.number;
            this.expand = expand;
            source = new SimpleRenderNode.Value(key, Map.of(), null, null, root.dataStamp, root.data);
        }
        public String key() { return key; }
        public RenderNode host() {
            var current = (SimpleRenderRoot) forest.root();
            var node = current.version.nodes.get(identity);
            return node == null ? initial.get() : node;
        }
        public ValueSource source() { return source; }
        public Stamp applied() { return applied; }
        public void update() {
            rows = expand.apply(Objects.requireNonNull(initial.get()));
            applied = source.stamp();
        }
    }
}

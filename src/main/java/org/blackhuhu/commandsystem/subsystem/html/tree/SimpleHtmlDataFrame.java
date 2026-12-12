package org.blackhuhu.commandsystem.subsystem.html.tree;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.html.file.scope.CompiledTree;
import org.blackhuhu.commandsystem.api.html.tree.*;
import org.blackhuhu.commandsystem.api.html.tree.box.RenderBox;
import org.blackhuhu.commandsystem.api.html.tree.update.ReloadForest;
import org.blackhuhu.commandsystem.api.html.tree.update.ReloadLevel;
import org.blackhuhu.commandsystem.subsystem.html.css.SimpleCssEngine;
import org.blackhuhu.commandsystem.subsystem.html.css.SimpleCssIdentity;

import java.util.*;
import java.util.stream.Collectors;

/** 一次更新消费一个固定批次。只有结构帧走同级匹配；数据帧按已有节点取值。
 * if/for 的成员变化只在挂载点展开结构，保留其余作用域。 */
final class SimpleHtmlDataFrame {
    private final HtmlPageImpl page;
    private final boolean file;
    private final boolean data;
    private final Map<SimpleRenderRoot, SimpleCssEngine> engines = new IdentityHashMap<>();
    private final Map<RenderNode, ReloadLevel> targets = new LinkedHashMap<>();
    boolean layout;
    boolean structure;

    SimpleHtmlDataFrame(HtmlPageImpl page, ReloadForest.Batch batch, boolean file, boolean data) {
        this.page = page;
        this.file = file;
        this.data = data;
        if (batch != null) batch.roots().forEach(this::collect);
    }

    private void collect(ReloadForest.Entry entry) {
        if (entry.level() == ReloadLevel.STRUCTURE) structure = true;
        else targets.put(entry.node(), entry.level());
        entry.children().forEach(this::collect);
    }

    void run(SimpleRenderRoot root, HtmlDocuments.Document document, DataObject submitted) {
        root.requireWriter();
        if (structure || file || data) {
            root.document = document;
            root.data = HtmlScripts.snapshot(page, root, submitted, file);
            refresh(root, document.template(), structure, structure || file);
        } else {
            // 命中、焦点或局部更新只访问批次中的节点和需要继承其变化的分支。
            for (var target : targets.entrySet()) {
                var node = (SimpleRenderNode) target.getKey();
                if (!node.closed()) local(node, target.getValue() == ReloadLevel.STYLE);
            }
        }
    }

    private void local(SimpleRenderNode node, boolean style) {
        Map<String, String> previous = node.values();
        sync(node, style);
        if (previous != node.values()) {
            for (var child : node.nodes) local((SimpleRenderNode) child, false);
        }
    }

    private void refresh(SimpleRenderRoot root, CompiledTree template, boolean rebuild, boolean style) {
        if (rebuild) {
            layout = true;
            structure = true;
            root.template = template;
            root.nodes = match(root, root.container, root.identity, root.nodes, template.nodes());
        }
        var children = new ArrayList<RenderRoot>();
        visit(root.nodes, children, rebuild, style);
        if (!root.roots.equals(children)) root.roots = List.copyOf(children);
        root.ready = true;
    }

    private List<RenderNode> match(SimpleRenderRoot root, RenderBox parent, SimpleCssIdentity identity,
                                   List<RenderNode> old, List<CompiledTree.Node> declarations) {
        var nodes = SimpleDiff.match(old, declarations, parent, root);
        // 所有兄弟的顺序在匹配相邻/后续兄弟选择器前一次性确定。
        for (var node : nodes) identity.removeChild(node.identity);
        for (int i = 0; i < nodes.size(); i++) {
            var node = nodes.get(i);
            identity.addChild(node.identity);
            node.siblingIndex = i;
            node.declaration = declarations.get(i);
            node.nodes = match(root, node, node.identity, node.nodes, node.declaration.children());
            if (node.declaration.content() == null) {
                node.scopes.forEach(SimpleRenderRoot::retire);
                node.scopes = List.of();
                node.boxes = List.copyOf(node.nodes);
            }
        }
        return List.copyOf(nodes);
    }

    private void visit(List<RenderNode> nodes, List<RenderRoot> children, boolean rebuild, boolean style) {
        for (var current : nodes) {
            var node = (SimpleRenderNode) current;
            sync(node, style || targets.get(node) == ReloadLevel.STYLE);
            if (node.declaration.content() == null) visit(node.nodes, children, rebuild, style);
            else {
                expand(node, rebuild, style);
                children.addAll(node.scopes);
            }
        }
    }

    private void sync(SimpleRenderNode node, boolean style) {
        if (style) {
            var css = engines.computeIfAbsent(node.root, root -> {
                var engine = new SimpleCssEngine();
                root.cssLists().forEach(engine::pushRuleList);
                return engine;
            });
            node.states = page.states(node);
            css.apply(node.identity, node.states.stream().map(s -> s.name().toLowerCase(Locale.ROOT))
                    .collect(Collectors.toSet()));
        }
        layout |= node.publish(HtmlBindings.resolve(node));
    }

    private void expand(SimpleRenderNode host, boolean rebuild, boolean style) {
        var parent = host.root;
        var declaration = host.declaration;
        var rows = HtmlBindings.rows(host);
        var available = new LinkedHashMap<Object, SimpleRenderRoot>();
        for (var child : host.scopes) available.put(child.rowKey, child);
        var scopes = new ArrayList<SimpleRenderRoot>();
        for (var key : rows.keySet()) {
            var child = available.remove(key);
            if (child == null) {
                child = new SimpleRenderRoot(host);
                child.rowKey = key;
            }
            scopes.add(child);
        }
        if (!host.scopes.equals(scopes)) {
            available.values().forEach(SimpleRenderRoot::retire);
            host.scopes = List.copyOf(scopes);
            host.boxes = scopes.stream().map(SimpleRenderRoot::box).toList();
            structure = layout = true;
        }
        for (var child : scopes) {
            var local = rows.get(child.rowKey);
            var source = parent;
            CompiledTree template = declaration.content();
            if (!declaration.importPath().isEmpty()) {
                var imported = parent.document.imports().get(declaration.importPath());
                if (imported == null) throw new IllegalArgumentException("未导入的组件 " + declaration.importPath());
                child.document = imported;
                template = imported.template();
                child.slot = new SimpleRenderRoot.Projection(parent, declaration.content(), local);
                DataObject arguments = local;
                for (String parameter : imported.file().parameterKeys()) {
                    String key = parameter.toLowerCase(Locale.ROOT);
                    String binding = host.attrs().get(key + ":");
                    if (binding != null) {
                        var value = HtmlBindings.read(arguments, binding);
                        local = value == null ? local.without(parameter) : local.with(parameter, value);
                    } else if (host.attrs().containsKey(key)) local = local.with(parameter, host.attrs().get(key));
                }
                child.data = HtmlScripts.snapshot(page, child, local, file);
            } else {
                if (declaration.matchKey().tag().equals("slot") && parent.slot != null
                        && !parent.slot.content().nodes().isEmpty()) {
                    source = parent.slot.source();
                    template = parent.slot.content();
                    local = parent.slot.data();
                }
                if (child.ownsScript) child.releaseScript();
                child.document = source.document;
                child.slot = source.slot;
                child.script = source.script;
                child.data = local;
            }
            boolean replace = rebuild || child.template != template;
            refresh(child, template, replace, style || replace);
        }
    }
}

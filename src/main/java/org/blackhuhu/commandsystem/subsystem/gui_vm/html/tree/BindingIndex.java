package org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.sub_system.html.css.*;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderRoot;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.data.ValueSource;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.update.ReloadLevel;
import org.blackhuhu.commandsystem.auto_register.html.GuiPageLua;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.css.SimpleCssEngine;

import java.util.*;
import java.util.function.BiConsumer;

import static org.blackhuhu.commandsystem.api.sub_system.html.tree.update.ReloadLevel.*;

/** 每份缓冲独立维护索引。字段和选择器只保存该缓冲里的使用者，删除时同步解除。 */
final class BindingIndex {
    record Field(RenderRoot.Identity scope, String key) {}
    private final Map<Field,Set<SimpleRenderNode>> fields = new HashMap<>();
    private final Map<String,Set<SimpleRenderNode>> selectors = new HashMap<>();
    private final Map<String,Set<SimpleRenderRoot>> files = new HashMap<>();
    private final Map<SimpleRenderRoot,Set<SimpleRenderNode>> handlers = new IdentityHashMap<>();
    private final Set<SimpleRenderNode> external = new LinkedHashSet<>();

    private static <K,V> void add(Map<K,Set<V>> map, K key, V value) {
        map.computeIfAbsent(key, ignored -> new LinkedHashSet<>()).add(value);
    }

    private static <K,V> void remove(Map<K,Set<V>> map, K key, V value) {
        var values = map.get(key);
        if (values != null && values.remove(value) && values.isEmpty()) map.remove(key);
    }

    void register(SimpleRenderRoot root) {
        if (root.file != null) add(files, root.file.path(), root);
    }

    Set<SimpleRenderRoot> owners(String file) { return files.getOrDefault(file, Set.of()); }
    Set<SimpleRenderNode> events(SimpleRenderRoot root) { return handlers.getOrDefault(root, Set.of()); }

    void remove(SimpleRenderRoot root) {
        if (root.file != null) remove(files, root.file.path(), root);
        handlers.remove(root);
    }

    private static String field(String path) {
        int dot = path.indexOf('.'), bracket = path.indexOf('[');
        int end = dot < 0 ? bracket : bracket < 0 ? dot : Math.min(dot, bracket);
        return end < 0 ? path : path.substring(0, end);
    }

    private static void dependency(Map<String,ReloadLevel> uses, String expression, ReloadLevel level) {
        String path = expression.trim();
        if (path.startsWith("self.")) path = path.substring(5);
        if (path.isEmpty() || !HtmlBindings.PATH.matcher(path).matches()) return;
        uses.merge(path, level, (first, second) -> first.ordinal() < second.ordinal() ? first : second);
    }

    private static void inline(Map<String,ReloadLevel> uses, String value) {
        var match = HtmlBindings.INLINE.matcher(value);
        while (match.find()) dependency(uses, match.group(1), VALUE);
    }

    void track(SimpleRenderNode node) {
        var uses = new LinkedHashMap<String,ReloadLevel>();
        node.attrs().forEach((key, value) -> {
            if (node.declaration.events().containsKey(key)) return;
            if (key.endsWith(":")) dependency(uses, value, VALUE);
            else inline(uses, value);
        });
        node.identity.declarations().values().forEach(value -> inline(uses, value));
        for (String expression : SimpleHtmlCompiler.expressions(node.declaration).values()) {
            String raw = expression.trim();
            var loop = HtmlBindings.LOOP.matcher(raw);
            if (loop.matches()) raw = loop.group(3);
            else if (raw.startsWith("!")) raw = raw.substring(1).trim();
            else if (raw.startsWith("not ")) raw = raw.substring(4).trim();
            if (HtmlBindings.PATH.matcher(raw).matches()) dependency(uses, raw, STRUCTURE);
            else uses.put("*", STRUCTURE);
        }
        bind(node, Map.copyOf(uses));
    }

    void bind(SimpleRenderNode node, Map<String,ReloadLevel> uses) {
        var key = node.matchKey();
        add(selectors, "*", node);
        add(selectors, key.tag(), node);
        if (!key.id().isEmpty()) add(selectors, "#" + key.id(), node);
        key.classes().forEach(name -> add(selectors, "." + name, node));
        if (!node.declaration.events().isEmpty()) add(handlers, node.root, node);
        else remove(handlers, node.root, node);
        if (!uses.equals(node.dependencies)) {
            node.inputs.forEach(input -> remove(fields, input, node));
            var inputs = new HashSet<Field>();
            for (String path : uses.keySet()) {
                String name = field(path);
                for (var root = node.root; root != null; root = root.host == null ? null : root.host.root)
                    inputs.add(new Field(root.identity(), name));
            }
            node.inputs = Set.copyOf(inputs);
            for (var input : inputs) add(fields, input, node);
            node.dependencies = uses;
        }
        watches(node);
    }

    void watches(SimpleRenderNode node) {
        // 外部工厂可以提供仅暴露 stamp 的活动来源。内置分域和冻结快照均由字段索引唤醒。
        if (node.watchers.stream().anyMatch(w -> !(w.source() instanceof ValueSource.Snapshot))) external.add(node);
        else external.remove(node);
    }

    void pollExternal() {
        for (var host : external) for (var watch : host.watchers) {
            if (watch.applied() == null || !watch.applied().same(watch.source().stamp())) {
                host.root.reloadForest().markNode(host.root, host, STRUCTURE);
                break;
            }
        }
    }

    void remove(SimpleRenderNode node) {
        node.inputs.forEach(input -> remove(fields, input, node));
        var key = node.matchKey();
        remove(selectors, "*", node);
        remove(selectors, key.tag(), node);
        remove(selectors, "#" + key.id(), node);
        key.classes().forEach(name -> remove(selectors, "." + name, node));
        remove(handlers, node.root, node);
        external.remove(node);
    }

    static boolean under(SimpleRenderRoot root, SimpleRenderRoot ancestor) {
        while (root != ancestor) {
            if (root.host == null) return false;
            root = root.host.root;
        }
        return true;
    }

    /** 本地循环变量、显式参数覆盖和私有 Lua 字段能遮蔽祖先的同名值。 */
    private static boolean inherits(SimpleRenderRoot root, SimpleRenderRoot owner, String field) {
        while (root != owner) {
            if (root == null || root.host == null || root.local.containsKey(field) || root.hidden.contains(field)
                    || root.lua() instanceof GuiPageLua.Binding binding && binding.shadows(field)) return false;
            root = root.host.root;
        }
        return true;
    }

    /** 数据库按整份快照通知，Lua 按作用域通知。先缩到变化字段，再比较已登记的完整路径。 */
    void data(SimpleRenderRoot owner, DataObject before, DataObject after, Set<String> committed,
              BiConsumer<SimpleRenderNode,ReloadLevel> mark) {
        var keys = new HashSet<>(before.values().keySet());
        keys.addAll(after.values().keySet());
        keys.removeIf(k -> !committed.contains(k) && Objects.equals(before.values().get(k), after.values().get(k)));
        if (keys.isEmpty()) return;
        for (String key : keys) {
            for (var node : fields.getOrDefault(new Field(owner.identity(), key), Set.of())) {
                if (!inherits(node.root, owner, key)) continue;
                node.dependencies.forEach((path, level) -> {
                    if (field(path).equals(key) && (committed.contains(key)
                            || !Objects.equals(HtmlBindings.read(before, path), HtmlBindings.read(after, path))))
                        mark.accept(node, level);
                });
            }
        }
        for (var node : fields.getOrDefault(new Field(owner.identity(), "*"), Set.of())) if (under(node.root, owner)) mark.accept(node, STRUCTURE);
    }

    /** 同时索引移除的旧选择器和新增的选择器，按最右段缩小候选，再交给完整匹配器。 */
    void styles(SimpleRenderRoot owner, List<CssRuleList> old, List<CssRuleList> next,
                BiConsumer<SimpleRenderNode,ReloadLevel> mark) {
        var before = old.stream().flatMap(s -> s.rules().stream()).toList();
        var after = next.stream().flatMap(s -> s.rules().stream()).toList();
        int prefix = 0, endA = before.size(), endB = after.size();
        while (prefix < Math.min(endA, endB) && before.get(prefix).equals(after.get(prefix))) prefix++;
        while (endA > prefix && endB > prefix && before.get(endA - 1).equals(after.get(endB - 1))) { endA--; endB--; }
        var rules = new LinkedHashSet<>(before.subList(prefix, endA));
        rules.addAll(after.subList(prefix, endB));
        var engine = new SimpleCssEngine();
        for (var rule : rules) {
            var indexKey = SimpleCssEngine.indexKey(rule.selector().getLast());
            for (var node : selectors.getOrDefault(indexKey, Set.of())) {
                if (under(node.root, owner) && engine.matches(rule, node.identity)) mark.accept(node, STYLE);
            }
        }
    }
}

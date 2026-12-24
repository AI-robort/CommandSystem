package org.blackhuhu.commandsystem.subsystem.html.tree;

import org.blackhuhu.commandsystem.api.subsystem.html.HtmlRegistry;
import org.blackhuhu.commandsystem.api.subsystem.html.file.FileNode;
import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderFunction;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.CssProperty;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.LayoutMethod;
import org.blackhuhu.commandsystem.subsystem.html.builtin.BoxPaint;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutionException;

/** 按属性键与生效值复用已转换参数和 CSS 函数。每一版只保留本次仍在使用的组合。 */
final class NodeCompiler {
    record Input(String key, String value) {}
    record Property(Object value, List<RenderFunction> functions) {}
    record Context(Map<String, String> literals, ScopeData scope, StyleSheet sheet,
                   StyleSheet.Target target, Map<String, String> matched) {
        static Context match(Map<String, String> literals, ScopeData scope, StyleSheet sheet, StyleSheet.Target target) {
            var matched = new LinkedHashMap<String, String>();
            sheet.apply(target, matched);
            return new Context(literals, scope, sheet, target, matched);
        }

        Context hover(Set<Long> hovered) {
            var updated = target.hovered(hovered);
            return updated == target ? this : match(literals, scope, sheet, updated);
        }

        Context substitute(FileNode file, ScopeData input) {
            var values = NodeCompiler.literals(file, input, 0, null);
            return literals.equals(values) ? this : new Context(values, scope, sheet, target, matched);
        }

        boolean equivalent(Context other) {
            return this == other || target.states().equals(other.target.states())
                    && sameDeclarations(literals, other.literals) && sameDeclarations(matched, other.matched);
        }

        private static boolean sameDeclarations(Map<String, String> a, Map<String, String> b) {
            if (a == b) return true;
            if (a.size() != b.size()) return false;
            // 背景别名、边距简写和扩展绘制均可能依赖声明顺序。
            var values = b.entrySet().iterator();
            for (var entry : a.entrySet()) if (!entry.equals(values.next())) return false;
            return true;
        }
    }

    private final HtmlRegistry registry;
    private final Map<Input, Property> previous;
    final Map<Input, Property> properties = new HashMap<>();
    int visits;

    NodeCompiler(HtmlRegistry registry, Map<Input, Property> previous) {
        this.registry = registry;
        this.previous = previous;
    }

    static Map<String, String> literals(FileNode file, ScopeData scope, long id, InputIndex inputs) {
        var literals = new LinkedHashMap<String, String>();
        file.getRenderData().values().forEach((key, value) -> {
            String raw = value.toJava(String.class);
            if (inputs != null) inputs.literal(id, file, key, raw);
            literals.put(key, scope.substitute(raw));
        });
        return literals;
    }

    CompiledNode compile(long id, FileNode file, CompiledNode old, ComponentBinding component,
                         CompiledNode parent, Context context, DataObject edits, PageScript.Bindings bindings,
                         ScopeData scope, Set<String> dirty)
            throws InterruptedException, ExecutionException {
        var resolved = bindings == null ? Map.<String, String>of() :
                bindings.resolve(scope, dirty, old == null || old.bindings() != bindings ? Map.of() : old.embedded());
        boolean sameComponent = old != null && old.component() == component && old.edits() == edits;
        if (sameComponent && old.bindings() == bindings && old.embedded().equals(resolved)
                && old.context().equivalent(context) && sameInheritance(old, parent)
                && (old.file() == file || old.file().getRenderMethods().equals(file.getRenderMethods())
                && old.file().getLayoutMethods().equals(file.getLayoutMethods()))) {
            return old.rebind(file, context);
        }
        visits++;
        var local = new LinkedHashMap<String, String>();
        component.defaults().forEach((key, value) -> StyleSheet.put(local, key, value));
        context.matched.forEach((key, value) -> {
            if (registry.css().declaration(key).isPresent()) StyleSheet.put(local, key, value);
        });

        var fields = new LinkedHashMap<String, Object>();
        context.literals.forEach((key, value) -> {
            if (registry.css().declaration(key).isPresent()) StyleSheet.put(local, key.toLowerCase(Locale.ROOT), value);
            else fields.put(key, value);
        });
        resolved.forEach((key, value) -> StyleSheet.put(local, key, value));
        var overrides = new HashSet<String>();
        if (edits != null) edits.values().forEach((key, value) -> {
            String normalized = key.toLowerCase(Locale.ROOT);
            if (!key.isBlank() && !key.chars().anyMatch(Character::isWhitespace)
                    && registry.css().declaration(normalized).isPresent()) {
                if (!value.current().isNull()) StyleSheet.put(local, normalized, value.toJava(Object.class).toString());
                else {
                    local.remove(normalized);
                    if (inherited(normalized)) overrides.add(normalized);
                    fields.put(normalized, value);
                }
            } else fields.put(key, value);
        });

        var styles = new LinkedHashMap<String, String>();
        for (var key : local.keySet()) if (inherited(key)) overrides.add(key);
        if (parent != null) parent.styles().forEach((key, value) -> {
            if (inherited(key) && !overrides.contains(key)) styles.put(key, value);
        });
        styles.putAll(local);

        var intrinsic = sameComponent ? old.intrinsic() : component.instance() == null
                ? List.<RenderFunction>of() : List.copyOf(component.instance().render());
        var methods = new ArrayList<>(file.getRenderMethods());
        methods.addAll(intrinsic);
        var layoutKeys = new HashSet<>(component.layouts());
        var inputs = new HashSet<String>();
        var applied = new HashMap<String, Property>();
        styles.forEach((key, raw) -> {
            var input = new Input(key, raw);
            var property = properties.computeIfAbsent(input, k -> old != null && raw.equals(old.styles().get(key))
                    ? old.properties().get(key) : prepare(k));
            applied.put(key, property);
            fields.put(key, property.value());
            methods.addAll(property.functions());
            var declared = registry.css().declaration(key).orElseThrow().layouts();
            if (declared.length != 0) inputs.add(key);
            for (String layout : declared) layoutKeys.add(layout.toLowerCase(Locale.ROOT));
        });
        // 稳定排序只把背景移到底层、边框移到上层，组件固有项保留原顺序。
        methods.sort(Comparator.comparingInt(BoxPaint::order));
        var layouts = new LinkedHashMap<String, LayoutMethod>();
        for (String name : registry.layouts().keys()) {
            if (!layoutKeys.contains(name) && !file.getLayoutMethods().containsKey(name)) continue;
            layouts.put(name, registry.layouts().get(name).orElseThrow());
            Collections.addAll(inputs, registry.layouts().declaration(name).orElseThrow().dependsOn());
        }

        var data = new org.blackhuhu.commandsystem.util.data_object.DataObject(fields);
        boolean sameData = old != null && old.data().getStates().equals(context.target.states())
                && NodeData.sameFields(old.data().fields, data);
        if (sameComponent && sameData && old.context() == context && old.file() == file && old.bindings() == bindings
                && old.embedded().equals(resolved) && old.styles().equals(styles) && old.overrides().equals(overrides)
                && old.renders().equals(methods) && old.layouts().equals(layouts)) return old;
        var functions = methods.equals(file.getRenderMethods()) ? file.getRenderMethods()
                : old != null && old.renders().equals(methods) ? old.renders() : List.copyOf(methods);
        return new CompiledNode(id, file, component, bindings, context,
                sameData ? old.data() : new NodeData(data, context.target.states()),
                edits, resolved, Collections.unmodifiableMap(styles), Set.copyOf(overrides), Map.copyOf(applied), intrinsic, functions,
                Collections.unmodifiableSequencedMap(layouts), Set.copyOf(inputs));
    }

    boolean inherited(String key) {
        return registry.css().declaration(key).orElseThrow().inherited();
    }

    private boolean sameInheritance(CompiledNode old, CompiledNode parent) {
        if (parent == null) return true;
        for (var entry : parent.styles().entrySet()) {
            String key = entry.getKey();
            if (!old.overrides().contains(key) && inherited(key)
                    && !entry.getValue().equals(old.styles().get(key))) return false;
        }
        for (var key : old.styles().keySet())
            if (!old.overrides().contains(key) && inherited(key) && !parent.styles().containsKey(key)) return false;
        return true;
    }

    private Property prepare(Input input) {
        var old = previous.get(input);
        if (old != null) return old;
        var css = registry.css().get(input.key()).orElseThrow();
        return property(css, input.value());
    }

    private static <T> Property property(CssProperty<T> css, String input) {
        T value = Objects.requireNonNull(css.compute(input), "CSS 转换返回 null");
        return new Property(value, List.copyOf(css.render(value)));
    }
}

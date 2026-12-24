package org.blackhuhu.commandsystem.subsystem.html.tree;

import org.blackhuhu.commandsystem.api.subsystem.html.HtmlRegistry;
import org.blackhuhu.commandsystem.api.subsystem.html.file.FileNode;
import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderFunction;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.CssProperty;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.LayoutMethod;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 按属性键与生效值复用已转换参数和 CSS 函数。每一版只保留本次仍在使用的组合。 */
final class NodeCompiler {
    record Input(String key, String value) {}
    record Property(Object value, List<RenderFunction> functions) {}

    private final HtmlRegistry registry;
    private final Map<Input, Property> previous;
    final Map<Input, Property> properties = new HashMap<>();

    NodeCompiler(HtmlRegistry registry, Map<Input, Property> previous) {
        this.registry = registry;
        this.previous = previous;
    }

    static Map<String, String> literals(FileNode file, ScopeData scope) {
        var literals = new LinkedHashMap<String, String>();
        file.getRenderData().values().forEach((key, value) ->
                literals.put(key, scope.substitute(value.toJava(String.class))));
        return literals;
    }

    CompiledNode compile(long id, FileNode file, CompiledNode old, ComponentBinding component,
                         CompiledNode parent, Map<String, String> literals, DataObject edits,
                         StyleSheet sheet, StyleSheet.Target target, ScopeData scope) {
        var styles = new LinkedHashMap<String, String>();
        if (parent != null) parent.styles().forEach((key, value) -> {
            if (registry.css().declaration(key).orElseThrow().inherited()) styles.put(key, value);
        });
        styles.putAll(component.defaults());
        var matched = new LinkedHashMap<String, String>();
        sheet.apply(target, matched);
        matched.forEach((key, value) -> {
            if (registry.css().declaration(key).isPresent()) styles.put(key, value);
        });

        var fields = new LinkedHashMap<String, Object>();
        literals.forEach((key, value) -> {
            if (registry.css().declaration(key).isPresent()) styles.put(key.toLowerCase(Locale.ROOT), value);
            else fields.put(key, value);
        });
        // 已登记样式的简单字段引用可从外部参数取值。其他表达式留给所属脚本作用域。
        file.getLuaBindings().forEach((key, expression) -> {
            if (registry.css().declaration(key).isPresent() && expression.matches("[\\w.-]+")) {
                scope.find(expression).filter(v -> !v.current().isNull()).ifPresent(value ->
                        styles.put(key.toLowerCase(Locale.ROOT), value.toJava(Object.class).toString()));
            }
        });
        if (edits != null) edits.values().forEach((key, value) -> {
            String normalized = key.toLowerCase(Locale.ROOT);
            if (!key.isBlank() && !key.chars().anyMatch(Character::isWhitespace)
                    && registry.css().declaration(normalized).isPresent()) {
                if (!value.current().isNull()) styles.put(normalized, value.toJava(Object.class).toString());
                else {
                    styles.remove(normalized);
                    fields.put(normalized, value);
                }
            } else fields.put(key, value);
        });

        boolean sameComponent = old != null && old.component() == component && old.edits() == edits;
        var intrinsic = sameComponent ? old.intrinsic() : component.instance() == null
                ? List.<RenderFunction>of() : List.copyOf(component.instance().render());
        var methods = new ArrayList<>(file.getRenderMethods());
        methods.addAll(intrinsic);
        var layoutKeys = new HashSet<>(component.layouts());
        var inputs = new HashSet<String>();
        styles.forEach((key, raw) -> {
            var input = new Input(key, raw);
            var property = properties.computeIfAbsent(input, this::prepare);
            fields.put(key, property.value());
            methods.addAll(property.functions());
            var declared = registry.css().declaration(key).orElseThrow().layouts();
            if (declared.length != 0) inputs.add(key);
            for (String layout : declared) layoutKeys.add(layout.toLowerCase(Locale.ROOT));
        });
        var layouts = new LinkedHashMap<String, LayoutMethod>();
        for (String name : registry.layouts().keys()) {
            if (!layoutKeys.contains(name) && !file.getLayoutMethods().containsKey(name)) continue;
            layouts.put(name, registry.layouts().get(name).orElseThrow());
            Collections.addAll(inputs, registry.layouts().declaration(name).orElseThrow().dependsOn());
        }

        var data = new org.blackhuhu.commandsystem.util.data_object.DataObject(fields);
        boolean sameData = old != null && old.data().getStates().equals(target.states())
                && NodeData.sameFields(old.data().fields, data);
        if (sameComponent && sameData && old.file() == file && old.styles().equals(styles)
                && old.renders().equals(methods) && old.layouts().equals(layouts)) return old;
        var functions = methods.equals(file.getRenderMethods()) ? file.getRenderMethods()
                : old != null && old.renders().equals(methods) ? old.renders() : List.copyOf(methods);
        return new CompiledNode(id, file, component, sameData ? old.data() : new NodeData(data, target.states()),
                edits, Collections.unmodifiableMap(styles), intrinsic, functions,
                Collections.unmodifiableSequencedMap(layouts), Set.copyOf(inputs));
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

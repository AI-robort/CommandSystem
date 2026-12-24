package org.blackhuhu.commandsystem.subsystem.html.tree;

import org.blackhuhu.commandsystem.api.subsystem.html.HtmlRegistry;
import org.blackhuhu.commandsystem.api.subsystem.html.file.FileNode;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.HtmlComponent;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 工厂的写入入口只在 create 期间有效。默认样式和排布随实例一起复用。 */
record ComponentBinding(HtmlComponent.Instance instance, Map<String, String> defaults, Set<String> layouts) {
    private static final ComponentBinding EMPTY = new ComponentBinding(null, Map.of(), Set.of());

    static ComponentBinding create(FileNode node, HtmlRegistry registry) {
        var factory = registry.components().get(node.getTag());
        if (factory.isEmpty()) return EMPTY;
        var bindings = new Defaults(registry);
        try {
            var component = Objects.requireNonNull(factory.get().create(node, bindings), "组件工厂返回 null");
            return new ComponentBinding(component, Collections.unmodifiableMap(bindings.styles), Set.copyOf(bindings.layouts));
        } finally {
            bindings.open = false;
        }
    }

    private static final class Defaults implements HtmlComponent.Bindings {
        final HtmlRegistry registry;
        final Map<String, String> styles = new LinkedHashMap<>();
        final Set<String> layouts = new LinkedHashSet<>();
        boolean open = true;

        Defaults(HtmlRegistry registry) { this.registry = registry; }

        @Override public void style(String key, String value) {
            if (!open) throw new IllegalStateException("组件绑定阶段已结束");
            if (registry.css().declaration(key).isEmpty()) throw new IllegalArgumentException("未登记的 CSS 属性 " + key);
            styles.put(key.toLowerCase(Locale.ROOT), Objects.requireNonNull(value));
        }

        @Override public void layout(String key) {
            if (!open) throw new IllegalStateException("组件绑定阶段已结束");
            if (registry.layouts().declaration(key).isEmpty()) throw new IllegalArgumentException("未登记的排布方法 " + key);
            layouts.add(key.toLowerCase(Locale.ROOT));
        }
    }
}

package org.blackhuhu.commandsystem.subsystem.html;

import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.subsystem.html.HtmlRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.CssProperty;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.HtmlComponent;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.HtmlRef;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.LayoutMethod;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.ScopeMethod;
import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterComponent;
import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterCss;
import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterLayout;
import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterScope;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderLayer;
import org.blackhuhu.commandsystem.register_list.HtmlMethodRegister;
import org.jetbrains.annotations.ApiStatus;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiFunction;

/** 逻辑客户端共享 HTML 能力。页面归各自的 GuiVM 持有，查询页面不产生额外绑定。 */
public final class HtmlRegistryImpl implements HtmlRegistry {
    private static volatile HtmlRegistryImpl instance;
    private final HtmlTable<HtmlComponent, RegisterComponent> components = new HtmlTable<>(HtmlMethodRegister.COMPONENTS);
    private final HtmlTable<CssProperty<?>, RegisterCss> css = new HtmlTable<>(HtmlMethodRegister.CSS);
    private final HtmlTable<LayoutMethod, RegisterLayout> layouts = new HtmlTable<>(HtmlMethodRegister.LAYOUTS);
    private final HtmlTable<ScopeMethod, RegisterScope> scopes = new HtmlTable<>(HtmlMethodRegister.SCOPES);
    private final List<HtmlTable<?, ?>> tables = List.of(components, css, layouts, scopes);
    private final BiFunction<GuiVM, String, RenderLayer> layer;

    private HtmlRegistryImpl(BiFunction<GuiVM, String, RenderLayer> layer) {
        this.layer = Objects.requireNonNull(layer);
        tables.forEach(HtmlTable::install);
        validate();
        layouts.publish(Comparator.comparing(RegisterLayout::afterChildren).thenComparingInt(RegisterLayout::order));
        components.publish();
        css.publish();
        scopes.publish();
    }

    public static HtmlRegistry getInstance() {
        var current = instance;
        if (current == null) throw new IllegalStateException("客户端 HTML 注册表未启动");
        return current;
    }

    @Override public Optional<HtmlRef> getRef(GuiVM guiVM) {
        Objects.requireNonNull(guiVM);
        if (this != instance) return Optional.empty();
        var target = layer.apply(guiVM, KEY);
        return target instanceof HtmlRef ref && !ref.isClosed() ? Optional.of(ref) : Optional.empty();
    }

    @Override public Table<HtmlComponent, RegisterComponent> components() { return components; }
    @Override public Table<CssProperty<?>, RegisterCss> css() { return css; }
    @Override public Table<LayoutMethod, RegisterLayout> layouts() { return layouts; }
    @Override public Table<ScopeMethod, RegisterScope> scopes() { return scopes; }

    /** 先收齐所有胜出声明。跨表引用只查元数据，允许 CSS 引用扫描顺序靠后的类。 */
    private void validate() {
        for (String key : css.keys()) {
            var spec = css.declaration(key).orElseThrow();
            for (String layout : spec.layouts())
                if (layouts.declaration(layout).isEmpty())
                    throw new IllegalArgumentException("CSS 属性 " + key + " 引用了未登记的排布方法 " + layout);
        }
        // 参数还可以来自实例数据，无需把每个 dependsOn 都登记成 CSS 属性。
        for (String key : layouts.keys()) {
            for (String dependency : layouts.declaration(key).orElseThrow().dependsOn()) {
                if (!HtmlMethodRegister.validKey(dependency))
                    throw new IllegalArgumentException("HTML 排布方法 " + key + " 的依赖键无效 " + dependency);
            }
        }
    }

    /** 与客户端 GuiVM 注册表一同装配和撤销。校验失败时不发布任何一张表。 */
    @ApiStatus.Internal
    public static final class Lifecycle {
        private Lifecycle() {}

        public static synchronized void start(BiFunction<GuiVM, String, RenderLayer> layer) {
            if (instance != null) throw new IllegalStateException("客户端 HTML 注册表已启动");
            instance = new HtmlRegistryImpl(layer);
        }

        public static synchronized void stop() {
            var previous = instance;
            instance = null;
            if (previous != null) previous.tables.forEach(HtmlTable::close);
        }
    }
}

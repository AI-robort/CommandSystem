package org.blackhuhu.commandsystem.register_list;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.subsystem.html.HtmlRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.CssProperty;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.HtmlComponent;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.LayoutMethod;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.ScopeMethod;
import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterComponent;
import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterCss;
import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterLayout;
import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterScope;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.AutoRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.version.VersionManager;
import org.jetbrains.annotations.ApiStatus;

import java.lang.annotation.Annotation;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/** 每类 HTML 能力单独选版。扫描时只读取 FML 提供的键和类名，不加载扩展类。 */
@ApiStatus.Internal
public final class HtmlMethodRegister<M, A extends Annotation> {
    public static final HtmlMethodRegister<HtmlComponent, RegisterComponent> COMPONENTS =
            new HtmlMethodRegister<>(HtmlComponent.class, RegisterComponent.class, RegisterComponent::value);
    public static final HtmlMethodRegister<CssProperty<?>, RegisterCss> CSS =
            new HtmlMethodRegister<>(CssProperty.class, RegisterCss.class, RegisterCss::value);
    public static final HtmlMethodRegister<LayoutMethod, RegisterLayout> LAYOUTS =
            new HtmlMethodRegister<>(LayoutMethod.class, RegisterLayout.class, RegisterLayout::value);
    public static final HtmlMethodRegister<ScopeMethod, RegisterScope> SCOPES =
            new HtmlMethodRegister<>(ScopeMethod.class, RegisterScope.class, RegisterScope::value);

    private final Class<? super M> contract;
    private final Class<A> marker;
    private final Function<A, String> name;
    private final Map<String, VersionManager.Entry<String>> selected = new LinkedHashMap<>();
    private final VersionManager<String, String> versions;

    private HtmlMethodRegister(Class<? super M> contract, Class<A> marker, Function<A, String> name) {
        this.contract = contract;
        this.marker = marker;
        this.name = name;
        versions = new VersionManager<>("client/html/" + marker.getSimpleName(), selected);
    }

    static void registerAll() {
        for (var table : List.of(COMPONENTS, CSS, LAYOUTS, SCOPES))
            AutoRegistry.registerVersionedHandler(table.marker, table::onScan);
    }

    public static boolean validKey(String key) {
        return !key.isEmpty() && key.codePoints().noneMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c));
    }

    /** 扫描、手动登记、引用校验和运行时查询必须使用相同的键。 */
    public String normalize(String key) {
        if (!validKey(Objects.requireNonNull(key)))
            throw new IllegalArgumentException("无效的 HTML 注册键 " + marker.getSimpleName() + " / " + key);
        return key.toLowerCase(Locale.ROOT);
    }

    /** 文件声明阶段只检查选中的键，不初始化客户端组件或方法。 */
    public boolean declared(String key) { return selected.containsKey(normalize(key)); }

    private void onScan(ModFileScanData.AnnotationData data, Dist dist, String modId, String version) {
        if (dist != Dist.CLIENT) return;
        String key = normalize((String) data.annotationData().get("value"));
        String owner = data.clazz().getClassName();
        versions.register(key, new VersionManager.Entry<>(version, modId, owner, owner));
    }

    /** 只解析本表胜出类，不执行类初始化。实例缓存属于本次客户端运行。 */
    public void install(HtmlRegistry.Table<M, A> table) {
        var loader = Thread.currentThread().getContextClassLoader();
        for (var entry : selected.values()) {
            try {
                // CssProperty<?> 只有擦除后的类令牌，先用 asSubclass 校验实际契约。
                @SuppressWarnings("unchecked")
                var type = (Class<? extends M>) Class.forName(entry.member(), false, loader).asSubclass(contract);
                table.register(type);
            } catch (ClassNotFoundException | ClassCastException invalid) {
                throw new IllegalArgumentException("无效的 HTML 注册类 " + marker.getSimpleName()
                        + " / " + entry.member(), invalid);
            }
        }
    }

    public A declaration(Class<? extends M> type) {
        var annotation = type.getDeclaredAnnotation(marker);
        var version = type.getDeclaredAnnotation(Version.class);
        if (!contract.isAssignableFrom(type) || annotation == null || version == null || version.value().isBlank())
            throw new IllegalArgumentException("无效的 HTML 声明 " + marker.getSimpleName() + " / " + type.getName());
        return annotation;
    }

    public String key(A annotation) {
        return normalize(name.apply(annotation));
    }
}

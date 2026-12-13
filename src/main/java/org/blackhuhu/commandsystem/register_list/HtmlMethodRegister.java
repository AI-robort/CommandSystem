package org.blackhuhu.commandsystem.register_list;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.modscan.ModAnnotation;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.apache.maven.artifact.versioning.DefaultArtifactVersion;
import org.blackhuhu.commandsystem.api.AutoRegistry;
import org.blackhuhu.commandsystem.api.sub_system.html.error.RegisterErrorHandler;
import org.blackhuhu.commandsystem.api.sub_system.html.layout.LayoutPhase;
import org.blackhuhu.commandsystem.api.sub_system.html.register.*;
import org.blackhuhu.commandsystem.api.sub_system.html.register.HtmlRegister.Domain;
import org.blackhuhu.commandsystem.api.sub_system.html.register.HtmlRegister.Registration;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.page.RegisterPageLua;
import org.blackhuhu.commandsystem.util.infrastructure.RegistrationFactory;
import org.blackhuhu.commandsystem.version.VersionManager;

import java.lang.annotation.Annotation;
import java.util.*;

/** 客户端只扫描一次。先按域和键选实现版本，实例化 HTML 模块时再校验胜出类和构造入口。 */
public final class HtmlMethodRegister implements AutoRegistry.VersionedRegistryHandler {
    public static final HtmlMethodRegister INSTANCE = new HtmlMethodRegister();

    private static final Map<Class<? extends Annotation>, Domain> DOMAINS = Map.of(
            RegisterComponent.class, Domain.COMPONENT, RegisterRenderPass.class, Domain.CSS,
            RegisterRender.class, Domain.RENDER, RegisterLayout.class, Domain.LAYOUT,
            RegisterEvent.class, Domain.EVENT, RegisterScope.class, Domain.SCOPE,
            RegisterPageLua.class, Domain.PAGE_LUA, RegisterErrorHandler.class, Domain.ERROR_HANDLER);

    // HTML 的能力版本独立于提供者自身的 @Version。
    private static final DefaultArtifactVersion API = new DefaultArtifactVersion("1.0.0");
    public static boolean supports(String since) {
        return since != null && !since.isBlank() && Character.isDigit(since.charAt(0))
                && new DefaultArtifactVersion(since).compareTo(API) <= 0;
    }

    private record Key(Domain domain, String name) {}
    private record Declaration(String since, int order, LayoutPhase phase, List<String> params, String strategy) {}
    private final Map<Key, VersionManager.Entry<Declaration>> selected = new LinkedHashMap<>();
    private final VersionManager<Key, Declaration> versions = new VersionManager<>("client/gui/html", selected);

    void registerHandlers() {
        DOMAINS.keySet().forEach(annotation -> AutoRegistry.registerVersionedHandler(annotation, this));
    }

    public static String normalize(Domain domain, String key) {
        if (key.isBlank() || key.chars().anyMatch(Character::isWhitespace)) throw new IllegalArgumentException("非法 HTML 键 " + key);
        return domain == Domain.PAGE_LUA || domain == Domain.ERROR_HANDLER ? key : key.toLowerCase(Locale.ROOT);
    }

    @Override public void register(ModFileScanData.AnnotationData data, Dist dist, String modId, String version) {
        if (dist != Dist.CLIENT) return;
        var annotation = data.annotationType().getClassName();
        var domain = DOMAINS.entrySet().stream().filter(e -> e.getKey().getName().equals(annotation))
                .findFirst().orElseThrow().getValue();
        var args = data.annotationData();
        var keys = switch (domain) {
            case LAYOUT, CSS, RENDER -> strings(args.get("value"));
            case ERROR_HANDLER -> List.of((String) args.get("key"));
            default -> List.of((String) args.get("name"));
        };
        if (keys.isEmpty()) throw new IllegalArgumentException("HTML 声明缺少键 " + data.clazz());
        LayoutPhase phase = domain == Domain.LAYOUT
                ? LayoutPhase.valueOf(((ModAnnotation.EnumHolder) args.get("phase")).value()) : null;
        var declaration = new Declaration((String) args.get("since"), (int) args.getOrDefault("order", 0),
                phase, strings(args.getOrDefault("params", List.of())), (String) args.getOrDefault("strategy", ""));
        if (!supports(declaration.since)) {
            com.mojang.logging.LogUtils.getLogger().warn("忽略 HTML 能力版本不支持的声明 {} / {}", data.clazz(), declaration.since);
            return;
        }
        var entry = new VersionManager.Entry<>(version, modId, data.clazz().getClassName(), declaration);
        for (String name : keys) versions.register(new Key(domain, normalize(domain, name)), entry);
    }

    private static List<String> strings(Object values) {
        if (values instanceof String[] array) return List.of(array);
        return ((List<?>) values).stream().map(String.class::cast).toList();
    }

    public void install(HtmlRegister target) {
        var loader = Thread.currentThread().getContextClassLoader();
        selected.forEach((key, winner) -> {
            try {
                var type = Class.forName(winner.member(), false, loader).asSubclass(key.domain.contract());
                var info = winner.declaration();
                var registration = new Registration(key.domain, key.name, info.since, type, winner.provider(),
                        info.order, info.phase, info.params, info.strategy);
                if (!target.register(registration, RegistrationFactory.factory(type))) {
                    throw new IllegalArgumentException("HTML 主键空间冲突 " + key);
                }
            } catch (ClassNotFoundException | RuntimeException ex) {
                throw new IllegalArgumentException("装配 HTML 下属声明失败 " + winner.member() + " / " + key, ex);
            }
        });
        target.freeze();
    }
}

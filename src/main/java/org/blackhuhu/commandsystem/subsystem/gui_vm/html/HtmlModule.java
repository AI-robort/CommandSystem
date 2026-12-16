package org.blackhuhu.commandsystem.subsystem.gui_vm.html;

import net.neoforged.neoforge.common.util.Lazy;
import org.blackhuhu.commandsystem.api.AutoRegistry;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.gui_vm.RegisterGuiModule;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.sub_system.html.*;
import org.blackhuhu.commandsystem.api.sub_system.html.css.CssProperty;
import org.blackhuhu.commandsystem.api.sub_system.html.error.ErrorHandler;
import org.blackhuhu.commandsystem.api.sub_system.html.file.component.Component;
import org.blackhuhu.commandsystem.api.sub_system.html.file.scope.ScopeMethod;
import org.blackhuhu.commandsystem.api.sub_system.html.layout.*;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.event.EventKey;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.page.PageLua;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.render.*;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.register_list.HtmlMethodRegister;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree.HtmlDocuments;
import org.blackhuhu.commandsystem.subsystem.gui_vm.RenderContextImpl;

import java.util.*;
import java.util.function.Supplier;

import static org.blackhuhu.commandsystem.register_list.HtmlMethodRegister.normalize;

/** 一个客户端一个模块。所有工厂延迟构造，页面载体每次创建，其他能力按声明归属共享。 */
@Version("1.0.0")
@RegisterGuiModule(key = HtmlRegistry.KEY)
public final class HtmlModule implements HtmlRegistry {
    private record Entry(Registration info, Supplier<?> factory) {}
    private final Map<String, Entry> main = new LinkedHashMap<>();
    private final Map<String, Entry> render = new HashMap<>(), pages = new HashMap<>(), errors = new HashMap<>();
    private final Map<Class<?>, Supplier<?>> shared = new IdentityHashMap<>();
    private final Map<RenderContext, HtmlPage> open = new IdentityHashMap<>();
    public final HtmlDocuments documents = new HtmlDocuments();
    private volatile boolean frozen;
    private static final Set<String> RESERVED = Set.of("and","break","do","else","elseif","end","false","for",
            "function","goto","if","in","local","nil","not","or","repeat","return","then","true","until","while","_ENV");

    private Map<String, Entry> table(Domain domain) {
        return switch (domain) {
            case PAGE_LUA -> pages;
            case RENDER -> render;
            case ERROR_HANDLER -> errors;
            default -> main;
        };
    }

    private Entry entry(Domain domain, String key) {
        var found = table(domain).get(normalize(domain, key));
        return found != null && (domain == Domain.UNKNOWN || domain == found.info.domain()
                || found.info.domain() == Domain.UNKNOWN) ? found : null;
    }

    private <T> T find(Domain domain, String key, Class<T> type) {
        var entry = entry(domain, key);
        if (entry == null) return null;
        var value = entry.factory.get();
        return type.isInstance(value) ? type.cast(value) : null;
    }

    @Override public Registration registration(String key) {
        var e = entry(Domain.UNKNOWN, key);
        return e == null ? null : e.info;
    }
    @Override public Registration registration(Domain domain, String key) {
        var e = entry(domain, key);
        return e == null || e.info.domain() != domain ? null : e.info;
    }
    @Override public boolean contains(String key) { return registration(key) != null; }
    @Override public boolean contains(Domain domain, String key) { return registration(domain, key) != null; }
    @Override public Object get(String key) { return find(Domain.UNKNOWN, key, Object.class); }
    @Override public Component component(String key) { return find(Domain.COMPONENT, key, Component.class); }
    @Override public RenderMethod render(String key) { return find(Domain.RENDER, key, RenderMethod.class); }
    @Override public CssProperty renderPass(String key) { return find(Domain.CSS, key, CssProperty.class); }
    @Override public LayoutStep layout(String key) { return find(Domain.LAYOUT, key, LayoutStep.class); }
    @Override public EventKey event(String key) { return find(Domain.EVENT, key, EventKey.class); }
    @Override public ScopeMethod scopeMethod(String key) {
        return contains(Domain.SCOPE, key) ? find(Domain.SCOPE, key, ScopeMethod.class) : null;
    }
    @Override public PageLua pageLua(String key) { return find(Domain.PAGE_LUA, key, PageLua.class); }
    @Override public ErrorHandler errorHandler(String key) { return find(Domain.ERROR_HANDLER, key, ErrorHandler.class); }
    @Override public boolean isScope(String tag) {
        var info = registration(Domain.COMPONENT, tag);
        return info != null && info.scopeBoundary();
    }
    @Override public List<Registration> layoutRegistrations(Collection<String> fields) {
        return fields.stream().map(k -> registration(Domain.LAYOUT, k)).filter(Objects::nonNull).distinct()
                .sorted(Comparator.comparingInt((Registration r) -> r.phase().order())
                        .thenComparingInt(Registration::order).thenComparing(Registration::key)).toList();
    }
    @Override public RenderPass buildRenderPass(String key, String value) {
        CssProperty property = renderPass(key);
        if (property == null) return null;
        RenderPass pass = property.renderFactory(value);
        if (pass == null) return null;
        var info = registration(key);
        return new RenderPass(info.key(), info.order(), pass.render());
    }

    @Override public synchronized boolean register(Registration r, Supplier<?> factory) {
        if (frozen) throw new IllegalStateException("HTML 注册已经冻结");
        var domain = r.domain();
        String key = normalize(domain, r.key());
        if (factory == null || !HtmlMethodRegister.supports(r.since())) return false;
        if (!domain.contract().isAssignableFrom(r.type()) || domain == Domain.SCOPE && key.equals("scope")
                || domain == Domain.LAYOUT && r.phase() == null
                || domain == Domain.ERROR_HANDLER && r.strategy().isBlank()
                || r.params().stream().distinct().count() != r.params().size()
                || r.params().stream().anyMatch(p -> !p.matches("[A-Za-z_][A-Za-z_0-9]*") || RESERVED.contains(p))) {
            throw new IllegalArgumentException("HTML 注册信息无效 " + r);
        }
        var table = table(domain);
        if (table.containsKey(key)) return false;
        var info = new Registration(domain, key, r.since(), r.type(), r.modId(), r.order(), r.phase(), r.params(), r.strategy());
        Supplier<?> checked = () -> info.type().cast(Objects.requireNonNull(factory.get(), key));
        Supplier<?> make = switch (domain) {
            case PAGE_LUA -> checked;
            case RENDER, UNKNOWN -> Lazy.of(checked::get);
            default -> shared.computeIfAbsent(r.type(), ignored -> Lazy.of(checked::get));
        };
        table.put(key, new Entry(info, make));
        return true;
    }
    @Override public boolean registerRender(String key, String since, int order, RenderMethod method) {
        return register(new Registration(Domain.RENDER,key,since,method.getClass(),"manual",order,null,List.of(),""),()->method);
    }
    @Override public boolean register(String key, String since, Class<?> type, Supplier<?> factory) {
        var domains = Arrays.stream(Domain.values()).filter(d -> d != Domain.UNKNOWN && d.contract().isAssignableFrom(type)).toList();
        if (domains.size() != 1) throw new IllegalArgumentException("请明确注册域 " + type);
        var domain = domains.getFirst();
        return register(new Registration(domain,key,since,type,"manual",0,domain == Domain.LAYOUT ? LayoutPhase.RESOLVE : null,
                List.of(),domain == Domain.ERROR_HANDLER ? "reporter" : ""),factory);
    }
    @Override @Deprecated public boolean register(String key, String since, Supplier<?> factory) {
        return register(new Registration(Domain.UNKNOWN,key,since,Object.class,"manual",0,null,List.of(),""),factory);
    }
    @Override public synchronized void freeze() { frozen = true; }
    @Override public synchronized void init(DataObject data) {
        if (!frozen && AutoRegistry.isReady()) HtmlMethodRegister.INSTANCE.install(this);
    }
    @Override public synchronized Optional<HtmlPage> page(RenderContext context) {
        return context.hasLayer(KEY) ? Optional.ofNullable(open.get(RenderContextImpl.owner(context, KEY))) : Optional.empty();
    }
    public synchronized void attach(RenderContext context, HtmlPage page) {
        if (open.putIfAbsent(context, page) != null) throw new IllegalStateException("HTML 层已创建");
    }
    public synchronized void detach(RenderContext context, HtmlPage page) { open.remove(context, page); }
    @Override public boolean has(String key, Class<?> type, Class<?>... also) { return false; }
    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... also) { return Optional.empty(); }
    @Override public boolean release(String key) { return false; }
    @Override public void saveOnRelease() {
        List<HtmlPage> copy;
        synchronized (this) { copy = List.copyOf(open.values()); }
        copy.forEach(HtmlPage::close);
    }
}

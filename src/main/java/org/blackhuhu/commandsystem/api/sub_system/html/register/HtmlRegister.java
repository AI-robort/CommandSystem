package org.blackhuhu.commandsystem.api.sub_system.html.register;

import org.blackhuhu.commandsystem.api.sub_system.html.HtmlRegistry;
import org.blackhuhu.commandsystem.api.sub_system.html.css.CssProperty;
import org.blackhuhu.commandsystem.api.sub_system.html.error.ErrorHandler;
import org.blackhuhu.commandsystem.api.sub_system.html.file.component.Component;
import org.blackhuhu.commandsystem.api.sub_system.html.file.component.ScopeComponent;
import org.blackhuhu.commandsystem.api.sub_system.html.file.scope.ScopeMethod;
import org.blackhuhu.commandsystem.api.sub_system.html.layout.LayoutPhase;
import org.blackhuhu.commandsystem.api.sub_system.html.layout.LayoutStep;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.event.EventKey;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.page.PageLua;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.render.RenderMethod;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.render.RenderPass;

import java.util.Collection;
import java.util.List;
import java.util.function.Supplier;

/**
 * {@link HtmlRegistry} 直接实现的下属能力登记和查询契约。一个客户端的所有页面共用此表。
 * GuiVM 选择 HTML 渲染层，HTML 模块按本表选择组件、样式及其余下属方法。
 * 组件、CSS 属性、布局、事件及分域方法共用小写键空间。
 * 共享绘制方法使用独立的小写键空间。页面载体及错误处理器各有独立的大小写敏感键空间。
 *
 * <p>注册时检查版本、域和键冲突，只保存元数据与工厂。无状态执行器可在首次读取后复用，
 * 页面载体则按界面分别创建。查询缺失的元数据或能力时返回 null。
 * 读取元数据不调用工厂。
 */
public interface HtmlRegister {
    /** UNKNOWN 仅用于没有类型信息的旧工厂。 */
    enum Domain {
        /** {@link RegisterComponent} 声明的标签。 */
        COMPONENT("html.component", Component.class),
        /** {@link RegisterRenderPass} 声明的 CSS 属性工厂。 */
        CSS("html.css", CssProperty.class),
        /** {@link RegisterRender} 声明的共享绘制方法。 */
        RENDER("html.render", RenderMethod.class),
        /** {@link RegisterLayout} 声明的布局步骤。 */
        LAYOUT("html.layout", LayoutStep.class),
        /** {@link RegisterEvent} 声明的事件键和有序形参。 */
        EVENT("html.eventKey", EventKey.class),
        /** {@link RegisterScope} 声明的分域工厂。 */
        SCOPE("html.scope", ScopeMethod.class),
        /** {@link org.blackhuhu.commandsystem.api.sub_system.html.tree.page.RegisterPageLua} 声明的页面载体。 */
        PAGE_LUA("html.pageLua", PageLua.class),
        /** {@link org.blackhuhu.commandsystem.api.sub_system.html.error.RegisterErrorHandler} 声明的错误处理器。 */
        ERROR_HANDLER("html.errorHandler", ErrorHandler.class),
        UNKNOWN("html", Object.class);

        private final String module;
        private final Class<?> contract;

        Domain(String module, Class<?> contract) {
            this.module = module;
            this.contract = contract;
        }

        public String module() { return module; }
        public Class<?> contract() { return contract; }
    }

    /**
     * 已规范化的登记信息。key 非空且不含空白，type 须实现所属域的契约。
     * 分域方法不得使用保留属性 scope。布局必须指定 phase，错误处理器必须声明 strategy。
     * 事件参数按声明顺序保存，须为互异的 Lua 标识符，不能使用保留字或 _ENV。
     */
    record Registration(Domain domain, String key, String since, Class<?> type, String modId,
                        int order, LayoutPhase phase, List<String> params, String strategy) {
        public Registration {
            params = List.copyOf(params);
            strategy = strategy == null ? "" : strategy;
        }

        /** 组件类型是否声明了作用域边界。无需创建组件实例。 */
        public boolean scopeBoundary() {
            return domain == Domain.COMPONENT && ScopeComponent.class.isAssignableFrom(type);
        }
    }

    /** 发布只读注册结果。重复冻结无副作用，冻结后拒绝新登记，读取时才创建执行器。 */
    void freeze();

    /** 在共用键空间中查询。 */
    Registration registration(String key);

    /** 在指定注册域中查询，其他域的同名项不匹配。 */
    Registration registration(Domain domain, String key);

    boolean contains(String key);

    boolean contains(Domain domain, String key);

    /** 取得共用键空间中对应工厂提供的对象。 */
    Object get(String key);

    Component component(String tag);

    /** 同一客户端每个胜出键只创建一份无状态绘制方法。更新帧解析一次，所有引用该键的槽共用同一实例。 */
    RenderMethod render(String key);

    /** 取得 CSS 属性工厂。 */
    CssProperty renderPass(String key);

    LayoutStep layout(String key);

    EventKey event(String key);

    /** 属性扫描只使用明确登记的分域方法，不尝试运行无类型的旧工厂。 */
    ScopeMethod scopeMethod(String key);

    /** 每次请求创建独立的页面载体。由它为各作用域创建 Lua 调用包装对象，注册表不缓存页面载体。 */
    PageLua pageLua(String key);

    ErrorHandler errorHandler(String key);

    /** 查询组件的分域标记，不创建该组件。 */
    boolean isScope(String tag);

    /** 对实际出现的布局键去重，依次按阶段、顺序值及键排序，不创建步骤执行器。 */
    List<Registration> layoutRegistrations(Collection<String> fields);

    /** 用属性注册键与顺序构建绘制项。缺少属性或该属性只消费值时返回 null。 */
    RenderPass buildRenderPass(String key, String value);

    /** 登记共享绘制方法。键已占用或版本不适用时返回 false。 */
    boolean registerRender(String key, String since, int order, RenderMethod method);

    /** 按完整元数据登记。重复键或版本检查失败时保留已登记项并返回 false。 */
    boolean register(Registration registration, Supplier<?> factory);

    /** 由类型确定唯一注册域。类型对应多个域时须使用完整的 Registration。 */
    boolean register(String key, String since, Class<?> type, Supplier<?> factory);

    /**
     * 登记没有类型元数据的旧工厂，不参与自动分域。
     * @deprecated 使用提供类型或完整登记信息的重载。
     */
    @Deprecated
    boolean register(String key, String since, Supplier<?> factory);
}

package org.blackhuhu.commandsystem.api.subsystem.html;

import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.CssProperty;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.HtmlComponent;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.HtmlRef;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.LayoutMethod;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.ScopeMethod;
import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterComponent;
import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterCss;
import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterLayout;
import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterScope;
import org.blackhuhu.commandsystem.api.subsystem.html.render.VirtualNode;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;

import java.lang.annotation.Annotation;
import java.util.Optional;
import java.util.Set;

/**
 * 逻辑客户端共享的 HTML 注册表。组件、CSS、排布和作用域独立按键和 {@link Version} 选版。
 * 四张表的注册键统一按 {@link java.util.Locale#ROOT} 转为小写，允许跨表同名。
 *
 * <p>只对带 {@code :=} 的绑定按属性名查询 {@link #css()} 来区分 Lua 样式与节点事件。
 * 未命中 CSS 的绑定按原名归入 {@link VirtualNode#getOperations()}。普通等号属性不产生事件。
 *
 * <p>登记完成后统一校验 CSS 引用的排布键。组件和 CSS 直接提供渲染函数列表，
 * 更新帧保留组件固有的绘制项，测量和绘制共用同一份生效列表。
 *
 * <p>例如 {@code registry.css().declaration("color")} 只读注解，
 * {@code registry.css().get("color")} 才取得属性方法。
 * 使用 {@code registry.getRef(guiVM).flatMap(HtmlRef::getView)} 读取指定界面当前画面。
 */
public interface HtmlRegistry {
    /** 由 GuiVM 选用的渲染层键。 */
    String KEY = "html";

    /**
     * 只查询已有页面，不触发创建。
     *
     * @param guiVM 页面所属的界面实例
     * @return 该界面的 HTML 层，未装入或已关闭时为空
     */
    Optional<HtmlRef> getRef(GuiVM guiVM);

    /** {@return 为虚拟节点创建独立组件实例的工厂表} */
    Table<HtmlComponent, RegisterComponent> components();

    /** {@return 定义参数转换、样式继承和关联方法的 CSS 属性表} */
    Table<CssProperty<?>, RegisterCss> css();

    /** {@return 仅操作候选几何的排布方法表} */
    Table<LayoutMethod, RegisterLayout> layouts();

    /** {@return 为各宿主创建条件或循环等绑定的作用域工厂表} */
    Table<ScopeMethod, RegisterScope> scopes();

    /**
     * 一类能力的登记和查询入口。键不能为空白或包含空白，参数均不得为 null。
     * 自动注册由客户端注册处理器选版，再将胜出类交给相应表。
     * 查询无效键时抛出 {@link IllegalArgumentException}，传入 null 时抛出 {@link NullPointerException}。
     *
     * @param <M> 该表要求实现的接口
     * @param <A> 声明注册键和元数据的类注解
     */
    interface Table<M, A extends Annotation> {
        /**
         * 在装配阶段按本表注解取键并登记，不初始化业务对象。
         *
         * @param type 已通过本表版本选择的实现类
         * @throws IllegalArgumentException 缺少本表注解或有效版本，键无效或重复，或类型不是带可访问无参构造器的具体实现
         * @throws IllegalStateException 注册表已发布
         */
        void register(Class<? extends M> type);

        /** {@return 已登记键的只读集合} 查询不构造任何实例。 */
        Set<String> keys();

        /**
         * 只查看元数据，不构造业务实例。
         *
         * @param key 本表的注册键
         * @return 胜出类直接声明的登记注解，缺键时为空
         */
        Optional<A> declaration(String key);

        /**
         * 首次读取才创建实例，并发读取同一键复用本端同一个成功实例。
         *
         * @param key 本表的注册键
         * @return 对应的共享方法或工厂，未登记时为空
         * @throws IllegalStateException 构造失败，失败实例不对外发布
         */
        Optional<M> get(String key);
    }
}

package org.blackhuhu.commandsystem.api.sub_system.html;

import org.blackhuhu.commandsystem.api.gui_vm.GuiRegistry;
import org.blackhuhu.commandsystem.api.gui_vm.RegisterGuiModule;
import org.blackhuhu.commandsystem.api.gui_vm.RegisterRenderLayer;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.gui_vm.RenderLayerStore;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.sub_system.html.register.HtmlRegister;

import java.util.Optional;

/**
 * HTML 是 {@link GuiRegistry} 下属的客户端共享模块，本身承接 {@link HtmlRegister} 的登记和查询。
 * 实现类通过 {@link RegisterGuiModule} 以 {@link #KEY} 登记。调用方通过
 * {@code gui.get(HtmlRegistry.KEY, HtmlRegistry.class)} 取得本客户端的 HTML 注册表，
 * 可直接调用 {@link #component}、{@link #renderPass} 等入口。
 *
 * <p>注册桥将本客户端选出的 HTML 下属声明交给同一个模块，全部登记完成后调用
 * {@link #freeze()}。文件解析、组件编译、样式装配和页面创建共用这份登记结果。
 * 共享模块不保存某个页面的当前 Ref、事件调用入口或活动界面编号。
 *
 * <p>只有创建界面时选中了 {@link #KEY}，才由 {@link RegisterRenderLayer} 登记的
 * {@link HtmlPage.Factory} 创建这个界面的 HTML 层。各页面的业务数据分别存入
 * {@link RenderLayerStore}。跨层指令按原始上下文访问目标层的数据，不需要取得页面实例。
 */
public interface HtmlRegistry extends Module, HtmlRegister {
    /** GUI 共享模块、渲染层和客户端数据存储在各自的注册表中使用此键。 */
    String KEY = "html";

    /** 供页面宿主查询已装入的 HTML 层。关闭后、缺层或仅编号相同时均为空。 */
    Optional<HtmlPage> page(RenderContext context);
}

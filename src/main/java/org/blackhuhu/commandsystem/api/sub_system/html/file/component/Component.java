package org.blackhuhu.commandsystem.api.sub_system.html.file.component;

import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderNode;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.event.EventMethod;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.data.ValueSource;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.render.SlotDraft;

import java.util.Map;

/**
 * 组件标签的无状态共享能力，与 RegisterComponent 配对。
 * 绘制本身由 HtmlRegister 中注册的共享 RenderMethod 执行，不捕获某个节点的当前值。
 *
 * <p>组件工厂只生成静态绘制声明；更新器为当前实例绑定数据读取口与激活条件。
 * 声明未变时保留候选、Node 和 RenderSlot，不因业务值或纯视觉状态变化重建它们。
 * 默认事件与 Lua 事件独立于绘制表，后装的显式事件覆盖组件默认事件。
 */
public interface Component {

    /** 为每个节点创建私有状态；注册对象本身仍共享，节点释放时同步关闭实例。 */
    Instance instantiate();

    /**
     * GuiVM 在所属页面的 Lua 线程装配组件时传入本实例专属的渲染请求写口。
     * 组件从 {@link ClientRenderData.Source#guiVmId()} 读取所属界面的实例键，用同一写口提交和撤回请求。
     * 宿主在装配失败、组件释放或 VM 关闭时释放来源并撤回它的请求。
     * 换世界或重连后，宿主重新装配需要提交请求的组件，为新实例提供新的来源。
     * 默认沿用无参工厂，已有组件可以继续使用原有实例化方式。
     */
    default Instance instantiate(ClientRenderData.Source source) { return instantiate(); }

    /** 需要当前界面上下文的组件，由页面宿主按节点创建独占实例。 */
    interface Stateful extends Component {
        /** 上下文仅属于本次装配的 GuiVM，不得由共享组件跨页面持有。 */
        Instance instantiate(RenderContext context);
    }

    /** 组件实例只拥有本节点的编辑等状态，不持有 Root 或跨节点共享业务容器。 */
    interface Instance extends AutoCloseable {
        /** 合并已求值的外部输入与内部状态；未改变的外部值不得反复清空编辑状态。 */
        default Map<String, String> values(Map<String, String> resolved) { return resolved; }
        /** 组件自有绘制职责的稳定读取口；返回 null 时沿用普通声明来源。 */
        default ValueSource source(String key) { return null; }
        /** 装配显式事件后的实例拦截口；可先维护组件状态，再通知原事件。 */
        default Map<String, EventMethod> events(Map<String, EventMethod> declared) { return declared; }
        @Override default void close() {}
    }

    /**
     * 根据合并后的声明选择职责键、共享方法键及激活条件，不构造 RenderPass。
     * data 是装配输入，实例声明优先，CSS 补齐缺失键；不得捕获本次业务值作为绘制闭包。
     * 仅在首次装载或相关声明变化时调用；没有自身绘制职责可返回 null，静态候选可随模板复用。
     */
    SlotDraft renderFactory(Map<String, String> data);

    /** 组件默认事件表，只读、无 null；无默认事件返回空表，不在读取时执行事件。 */
    Map<String, EventMethod> defaultEvents(Map<String, String> data);

    /**
     * 更新阶段的动画推进；不得从绘制方法调用。
     * 数据只写当前节点，正常更新不清空已有业务值或动画状态；Lua 心跳由 Runtime 所有者驱动。
     */
    void tick(RenderNode node, float partialTick);
}

package org.blackhuhu.commandsystem.api.gui_vm;

import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.events.GuiEventListener;
import org.blackhuhu.commandsystem.api.DataObject;

/** GuiVM 内的一层屏幕渲染实例。每次创建界面时独立构造，状态仅属于当前界面。 */
public interface RenderLayer extends Renderable, GuiEventListener, AutoCloseable {
    /** 是否参与本次界面的输入目标选择。 */
    boolean isActive();

    /** 启用或停用本层的输入，不改变绘制顺序。 */
    void setActive(boolean active);

    /** 释放本层的订阅并归还所属界面的 {@link RenderLayerStore} 记录。重复关闭无副作用。 */
    @Override
    void close();

    /**
     * 由 {@link RegisterRenderLayer} 标注的可复用工厂。注册表只缓存工厂，
     * 每次调用都须创建独立的层，不得在共享字段中保存当前界面的状态。
     */
    @FunctionalInterface
    interface Factory {
        /**
         * 由 {@link GuiRegistry#create} 在客户端渲染线程调用。成功返回后由界面接管该层，
         * 有业务数据的层按自己的层键从客户端数据库取得 {@link RenderLayerStore}，
         * 使用本次 context 绑定该层的初始快照。若创建途中抛出异常，工厂负责清理尚未交付的资源及绑定。
         *
         * @param context 所属界面各层共用的上下文。层通过它发出指令，工厂不得跨界面缓存
         * @param data 创建界面时传入的数据快照
         * @return 仅供该 GuiVM 使用的非空新渲染层
         */
        RenderLayer create(RenderContext context, DataObject data);
    }
}

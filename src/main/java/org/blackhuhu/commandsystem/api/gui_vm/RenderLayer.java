package org.blackhuhu.commandsystem.api.gui_vm;

import net.minecraft.client.gui.components.Renderable;
import org.blackhuhu.commandsystem.api.DataObject;

/** GuiVM 内的一层屏幕渲染实例。每次创建界面时独立构造，状态仅属于当前界面。 */
public interface RenderLayer extends Renderable, AutoCloseable {
    /** 释放本层的订阅和资源。重复关闭无副作用。 */
    @Override
    void close();

    /** 由 {@link RegisterRenderLayer} 登记的可复用工厂。每次调用都须创建独立的层。 */
    @FunctionalInterface
    interface Factory {
        /**
         * 由 {@link GuiRegistry#create} 在客户端渲染线程调用。成功返回后由界面接管该层。
         * 创建失败时，工厂负责清理尚未交付的资源。
         *
         * @param context 所属界面各层共用的上下文，工厂不得跨界面缓存
         * @param data 创建界面时传入的业务快照
         * @return 仅供该 GuiVM 使用的非空新渲染层
         */
        RenderLayer create(RenderContext context, DataObject data);
    }
}

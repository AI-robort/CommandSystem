package org.blackhuhu.commandsystem.api.gui_vm;

import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.events.GuiEventListener;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry;

/** GuiVM 内的一层屏幕渲染实例。每次创建界面时独立构造，状态仅属于当前界面。 */
public interface RenderLayer extends Renderable, GuiEventListener, AutoCloseable {
    /** 是否参与本次界面的输入目标选择。 */
    boolean isActive();

    /** 启用或停用本层的输入，不改变绘制顺序。 */
    void setActive(boolean active);

    /** 释放本层持有的界面数据和订阅。 */
    @Override
    void close();

    /** 由 {@link RegisterRenderLayer} 标注的可复用工厂，不能在共享字段中保存当前界面的状态。 */
    interface Factory {
        /**
         * @param guiVmId 所属界面的运行时编号
         * @param commands 已绑定该界面身份的指令入口，关闭后拒绝投递
         * @param data 创建界面时传入的数据快照
         * @return 仅供该 GuiVM 使用的新渲染层
         */
        RenderLayer create(int guiVmId, BackendRegistry commands, DataObject data);
    }
}

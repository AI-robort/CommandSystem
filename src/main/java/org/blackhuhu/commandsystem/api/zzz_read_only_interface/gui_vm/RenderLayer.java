package org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm;

import org.blackhuhu.commandsystem.api.gui_vm.*;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;

/** 一个界面中的渲染层。由所属 {@link GuiVM} 分发邮箱帧、渲染帧和操作帧。 */
public interface RenderLayer {
    /** 由 {@link RegisterRenderLayer} 登记。工厂可跨界面复用，界面状态由各自的层实例持有。 */
    @FunctionalInterface
    interface Factory {
        /**
         * {@link GuiCreator} 为本次界面选中该层时调用一次。
         *
         * @param guiVM 该层所属的界面，同一界面的所有工厂收到同一个实例
         * @param data 创建本次界面时传入的初始化数据
         * @return 本次新建的非空渲染层，仅供传入的界面使用
         */
        RenderLayer create(GuiVM guiVM, DataObject data);
    }

    /**
     * 每轮绘制到本层时，GuiVM 先调用此方法，再调用本层的 {@link #render(RenderFrame)}。
     * 本层可以根据消息更新状态，也可以在此处或随后的本层绘制期间通过该帧发送消息。
     */
    void receiveMail(MailFrame frame);

    /** 在已有画面上绘制本层内容。各层收到同一个渲染帧实例。 */
    void render(RenderFrame frame);

    /** 本层位于最上层时，接收本次完整操作。 */
    void operate(OperationFrame frame);
}

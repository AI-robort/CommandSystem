package org.blackhuhu.commandsystem.api.gui_vm;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderLayer;

import java.util.UUID;

/** 由 {@link GuiCreator} 创建的客户端界面。每个实例独立持有自己的渲染层，逐帧复用。 */
public interface GuiVM {
    /** {@return 本次界面运行期间的唯一标识} 在创建首个层之前分配，重开同一界面也会生成新标识。 */
    UUID getKey();

    /**
     * 在客户端渲染线程从底层到顶层依次调用所有层的 {@link RenderLayer#render(RenderFrame)}。
     * 同一轮绘制中，每层收到的都是传入的 frame 本身，共用同一个绘图对象。
     */
    void render(RenderFrame frame);

    /** 将完整的操作帧只交给当前界面的最上层渲染层。 */
    void operate(OperationFrame frame);
}

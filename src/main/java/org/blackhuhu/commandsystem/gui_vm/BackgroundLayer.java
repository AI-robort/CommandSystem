package org.blackhuhu.commandsystem.gui_vm;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderLayer;
import org.jetbrains.annotations.ApiStatus;

/** 常驻页面在隐藏时只推进数据和排布，不提供绘图对象或鼠标位置。 */
@ApiStatus.Internal
public interface BackgroundLayer extends RenderLayer {
    boolean isClosed();
    void updateHidden(int width, int height);
}

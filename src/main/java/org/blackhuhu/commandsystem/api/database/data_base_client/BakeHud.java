package org.blackhuhu.commandsystem.api.database.data_base_client;

import net.minecraft.client.gui.GuiGraphics;

/** 在客户端渲染线程绘制本端未完成的烘焙任务。 */
@FunctionalInterface
public interface BakeHud {
    void render(GuiGraphics graphics);
}

package org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm;

import net.minecraft.client.gui.GuiGraphics;

/** 一轮界面绘制的上下文。屏幕尺寸和鼠标位置统一使用 Minecraft 缩放后的 GUI 坐标。 */
public interface RenderFrame {
    /** 本轮绘制使用的 Minecraft 绘图对象，仅在本轮渲染期间使用。 */
    GuiGraphics getGuiGraphics();

    /** 当前屏幕的 GUI 宽度，与 {@link GuiGraphics#guiWidth()} 一致。 */
    int getScreenWidth();

    /** 当前屏幕的 GUI 高度，与 {@link GuiGraphics#guiHeight()} 一致。 */
    int getScreenHeight();

    /** 鼠标相对屏幕左边缘的横坐标。 */
    int getMouseX();

    /** 鼠标相对屏幕上边缘的纵坐标。 */
    int getMouseY();

    /** Minecraft 传入本轮绘制的 tick 插值参数。 */
    float getPartialTick();
}

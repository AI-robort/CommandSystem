package org.blackhuhu.commandsystem.dashboard;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderFrame;

import java.util.function.Supplier;

/** Screen 只提供显示窗口。快捷键只处理窗口开关，操作键等待输入清单接入。 */
abstract class DashboardScreen extends Screen {
    @FunctionalInterface
    interface Shortcut { boolean matches(int key, int scan); }

    private final Supplier<GuiVM> display;
    private final Shortcut shortcut;

    DashboardScreen(String title, Supplier<GuiVM> display, Shortcut shortcut) {
        super(Component.translatable(title));
        this.display = display;
        this.shortcut = shortcut;
    }

    @Override protected void init() { display.get(); }
    @Override public boolean isPauseScreen() { return false; }

    @Override public boolean keyPressed(int key, int scan, int modifiers) {
        if (!shortcut.matches(key, scan)) return super.keyPressed(key, scan, modifiers);
        onClose();
        return true;
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        display.get().render(new Frame(graphics, mouseX, mouseY, partialTick));
    }

    private record Frame(GuiGraphics getGuiGraphics, int getMouseX, int getMouseY, float getPartialTick)
            implements RenderFrame {
        @Override public int getScreenWidth() { return getGuiGraphics.guiWidth(); }
        @Override public int getScreenHeight() { return getGuiGraphics.guiHeight(); }
    }
}

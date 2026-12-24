package org.blackhuhu.commandsystem.dashboard;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderFrame;
import org.blackhuhu.commandsystem.gui_vm.GuiRegistryImpl;
import org.blackhuhu.commandsystem.util.data_object.DataObject;

import java.util.List;

/** 缩放窗口时复用当前界面和文件订阅。 */
final class GuiFileScreen extends Screen {
    private GuiVM gui;

    GuiFileScreen() {
        super(Component.translatable("screen.commandsystem.gui_file"));
    }

    @Override protected void init() {
        if (gui == null) gui = GuiRegistryImpl.getInstance().create(List.of(GuiFileLayer.KEY), new DataObject());
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        gui.render(new Frame(graphics, mouseX, mouseY, partialTick));
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override public void removed() {
        try {
            if (gui instanceof AutoCloseable resource) resource.close();
        } catch (Exception failure) {
            throw new IllegalStateException("关闭文字预览失败", failure);
        } finally {
            gui = null;
            super.removed();
        }
    }

    private record Frame(GuiGraphics getGuiGraphics, int getMouseX, int getMouseY, float getPartialTick)
            implements RenderFrame {
        @Override public int getScreenWidth() { return getGuiGraphics.guiWidth(); }
        @Override public int getScreenHeight() { return getGuiGraphics.guiHeight(); }
    }
}

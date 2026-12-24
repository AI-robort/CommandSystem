package org.blackhuhu.commandsystem.dashboard;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.subsystem.html.HtmlRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.HtmlRef;
import org.blackhuhu.commandsystem.database.file.build;
import org.blackhuhu.commandsystem.gui_vm.GuiRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.html.HtmlRegistryImpl;
import org.blackhuhu.commandsystem.util.data_object.DataObject;

import java.util.List;
import java.util.Map;

/** 窗口缩放不重新申请页面，文件热更新由 HTML 层负责。 */
final class HtmlPreviewScreen extends Screen {
    private GuiVM gui;
    private HtmlRef page;

    HtmlPreviewScreen() {
        super(Component.translatable("screen.commandsystem.html_preview"));
    }

    @Override protected void init() {
        if (gui != null) return;
        var options = new DataObject(Map.of("path", build.GUI_SETTING.directory() + "/packs.html"));
        gui = GuiRegistryImpl.getInstance().create(List.of(HtmlRegistry.KEY), new DataObject(Map.of("html", options)));
        page = HtmlRegistryImpl.getInstance().getRef(gui).orElseThrow();
    }

    HtmlRef page() { return page; }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        gui.render(new Frame(graphics, mouseX, mouseY, partialTick));
        if (page.getView().isEmpty() && page.getLastError().isPresent())
            graphics.drawCenteredString(font, Component.translatable("screen.commandsystem.html_preview.invalid"),
                    width / 2, (height - font.lineHeight) / 2, 0xffffb9a1);
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override public void removed() {
        try {
            if (gui instanceof AutoCloseable resource) resource.close();
        } catch (Exception failure) {
            throw new IllegalStateException("关闭 HTML 预览失败", failure);
        } finally {
            page = null;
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

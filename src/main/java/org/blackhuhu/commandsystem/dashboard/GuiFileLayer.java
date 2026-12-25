package org.blackhuhu.commandsystem.dashboard;

import net.minecraft.client.Minecraft;
import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.gui_vm.MailFrame;
import org.blackhuhu.commandsystem.api.gui_vm.OperationFrame;
import org.blackhuhu.commandsystem.api.gui_vm.RegisterRenderLayer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderLayer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;

/** 每个界面单独持有文本和读取句柄。 */
final class GuiFileLayer implements RenderLayer {
    static final String KEY = "gui_file";
    private final GuiFileText text = new GuiFileText();
    private String content;

    @Version("1.0")
    @RegisterRenderLayer(key = KEY, order = 0)
    public static final class Factory implements RenderLayer.Factory {
        @Override public RenderLayer create(GuiVM guiVM, DataObject data) { return new GuiFileLayer(); }
    }

    @Override public void receiveMail(MailFrame frame) { content = text.current(); }
    @Override public void operate(OperationFrame frame) {}

    @Override public void render(RenderFrame frame) {
        var font = Minecraft.getInstance().font;
        frame.getGuiGraphics().drawCenteredString(font, content, frame.getScreenWidth() / 2,
                (frame.getScreenHeight() - font.lineHeight) / 2, 0xffffffff);
    }
}

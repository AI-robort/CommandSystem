package org.blackhuhu.commandsystem.dashboard;

import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.subsystem.html.HtmlRegistry;
import org.blackhuhu.commandsystem.gui_vm.GuiRegistryImpl;
import org.blackhuhu.commandsystem.util.data_object.DataObject;

import java.util.List;
import java.util.Map;

/** H 键只指定已有 HTML 层的文件入口。 */
final class ControlPackScreen extends DashboardScreen {
    static GuiVM gui;

    ControlPackScreen() {
        super("screen.commandsystem.html_preview", ControlPackScreen::getGuiVM, GuiFileKeys::matchesSelector);
    }

    static GuiVM getGuiVM() {
        if (gui == null) {
            var html = new DataObject(Map.of("build", "selector"));
            gui = GuiRegistryImpl.getInstance().create(List.of(HtmlRegistry.KEY),
                    new DataObject(Map.of(HtmlRegistry.KEY, html)));
        }
        return gui;
    }
}

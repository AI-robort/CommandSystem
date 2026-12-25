package org.blackhuhu.commandsystem.dashboard;

import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.subsystem.html.HtmlRegistry;
import org.blackhuhu.commandsystem.gui_vm.GuiRegistryImpl;
import org.blackhuhu.commandsystem.util.data_object.DataObject;

import java.util.List;
import java.util.Map;

/** 页面和手势各自按同一个项目键查找配置。 */
final class ControlPackScreen extends DashboardScreen {
    static GuiVM gui;

    ControlPackScreen() {
        super("screen.commandsystem.html_preview", ControlPackScreen::getGuiVM, GuiFileKeys::matchesSelector);
    }

    static GuiVM getGuiVM() {
        if (gui == null) {
            var html = new DataObject(Map.of("build", "selector"));
            gui = GuiRegistryImpl.getInstance().create(List.of(HtmlRegistry.KEY),
                    new DataObject(Map.of(HtmlRegistry.KEY, html, "gestures", html)));
        }
        return gui;
    }
}

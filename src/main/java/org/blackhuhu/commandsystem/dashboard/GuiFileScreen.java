package org.blackhuhu.commandsystem.dashboard;

import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.gui_vm.GuiRegistryImpl;
import org.blackhuhu.commandsystem.util.data_object.DataObject;

import java.util.List;

/** G 键预览与 H 键选择器分别持有自己的 GuiVM。 */
final class GuiFileScreen extends DashboardScreen {
    static GuiVM gui;

    GuiFileScreen() {
        super("screen.commandsystem.gui_file", GuiFileScreen::getGuiVM, GuiFileKeys::matchesFile);
    }

    static GuiVM getGuiVM() {
        if (gui == null) gui = GuiRegistryImpl.getInstance().create(List.of(GuiFileLayer.KEY), new DataObject());
        return gui;
    }
}

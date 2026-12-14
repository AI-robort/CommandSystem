package org.blackhuhu.commandsystem.dashboard;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.sub_system.command_system.CommandSystem;
import org.blackhuhu.commandsystem.api.sub_system.html.HtmlRegistry;
import org.blackhuhu.commandsystem.api.sub_system.html.file.ScreenPageSource;
import org.blackhuhu.commandsystem.auto_register.command_system.CustomGuiSettingFiles;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import org.blackhuhu.commandsystem.register_list.AutoRegistryHandler;
import org.lwjgl.glfw.GLFW;

import java.util.List;

/** 控制包选择页。一次打开持有一个 GuiVM，缩放窗口时只重新挂接绘制入口。 */
public final class ControlPackScreen extends Screen {
    @ScreenPageSource.Register
    public static final ScreenPageSource PAGE = GuiOpenHandler::page;

    private GuiVM vm;
    private Object binding;
    private boolean openingKeyHeld;

    public ControlPackScreen() {
        super(Component.translatable("screen.commandsystem.control_packs"));
    }

    @Override protected void init() {
        if (vm == null) {
            binding = DatabaseNetwork.client().accountTag();
            openingKeyHeld = GuiOpenHandler.keyHeld(minecraft);
            var empty = AutoRegistryHandler.createDataObjects().builder().build();
            var initial = empty.with("shortcut", GuiOpenHandler.OPEN.getTranslatedKeyMessage().getString());
            var html = empty.with("path", CommandSystem.KEY + ":" + PAGE.entryPath()).with("data", initial);
            vm = DatabaseNetwork.ClientEvents.gui().create(List.of(HtmlRegistry.KEY), empty.with("html", html));
        }
        addRenderableOnly(vm);
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override public void tick() {
        // 首次选包会从匿名目录切到账号目录，旧文件网不能跟随新的存储授权。
        if (vm != null && binding != DatabaseNetwork.client().accountTag()) {
            vm.close();
            vm = null;
            rebuildWidgets();
        }
    }

    @Override public void renderBackground(GuiGraphics graphics, int x, int y, float tick) {
        graphics.fillGradient(0, 0, width, height, 0xb00b1321, 0xdb080e19);
    }

    @Override public void removed() {
        try {
            if (vm != null) vm.close();
        } finally {
            vm = null;
            super.removed();
        }
    }

    @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (key == GLFW.GLFW_KEY_ESCAPE) return super.keyPressed(key, scanCode, modifiers);
        if (GuiOpenHandler.OPEN.matches(key, scanCode)) {
            if (!openingKeyHeld) {
                GuiOpenHandler.closingWithKey();
                onClose();
            }
            return true;
        }
        return vm.keyPressed(key, scanCode, modifiers) || super.keyPressed(key, scanCode, modifiers);
    }

    @Override public boolean keyReleased(int key, int scanCode, int modifiers) {
        if (GuiOpenHandler.OPEN.matches(key, scanCode)) {
            openingKeyHeld = false;
            return true;
        }
        return vm.keyReleased(key, scanCode, modifiers) || super.keyReleased(key, scanCode, modifiers);
    }

    @Override public boolean charTyped(char character, int modifiers) {
        return vm.charTyped(character, modifiers) || super.charTyped(character, modifiers);
    }

    @Override public void mouseMoved(double x, double y) { vm.mouseMoved(x, y); }

    @Override public boolean mouseClicked(double x, double y, int button) {
        if (GuiOpenHandler.OPEN.matchesMouse(button)) {
            onClose();
            return true;
        }
        return vm.mouseClicked(x, y, button);
    }

    @Override public boolean mouseReleased(double x, double y, int button) {
        return vm.mouseReleased(x, y, button);
    }

    @Override public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        return vm.mouseDragged(x, y, button, dx, dy);
    }

    @Override public boolean mouseScrolled(double x, double y, double dx, double dy) {
        return vm.mouseScrolled(x, y, dx, dy);
    }
}

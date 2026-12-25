package org.blackhuhu.commandsystem.dashboard;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderFrame;
import org.blackhuhu.commandsystem.gui_vm.GuiInput;
import org.lwjgl.glfw.GLFW;

import java.util.HashSet;
import java.util.Set;
import java.util.function.Supplier;

/** Screen 只转交游戏提供的原始输入和 GUI 坐标。开关快捷键与 Esc 始终归宿主。 */
abstract class DashboardScreen extends Screen {
    @FunctionalInterface
    interface Shortcut { boolean matches(int key, int scan); }

    private final Supplier<GuiVM> display;
    private final Shortcut shortcut;
    private GuiInput input;
    private boolean focused;

    DashboardScreen(String title, Supplier<GuiVM> display, Shortcut shortcut) {
        super(Component.translatable(title));
        this.display = display;
        this.shortcut = shortcut;
    }

    @Override protected void init() {
        input = GuiInput.of(display.get());
        focused = minecraft.isWindowActive();
    }
    @Override public boolean isPauseScreen() { return false; }

    @Override public boolean keyPressed(int key, int scan, int modifiers) {
        if (shortcut.matches(key, scan)) {
            onClose();
            return true;
        }
        if (key == GLFW.GLFW_KEY_ESCAPE) return super.keyPressed(key, scan, modifiers);
        return input != null && input.down(InputConstants.getKey(key, scan).getName(), -1,
                input.x(), input.y(), modifiers(modifiers)) || super.keyPressed(key, scan, modifiers);
    }

    @Override public boolean keyReleased(int key, int scan, int modifiers) {
        return input != null && input.up(InputConstants.getKey(key, scan).getName(), input.x(), input.y())
                || super.keyReleased(key, scan, modifiers);
    }

    private static Set<String> modifiers(int flags) {
        var result = new HashSet<String>();
        if ((flags & GLFW.GLFW_MOD_SHIFT) != 0 || hasShiftDown()) result.add("Shift");
        if ((flags & GLFW.GLFW_MOD_CONTROL) != 0 || hasControlDown()) result.add("Ctrl");
        if ((flags & GLFW.GLFW_MOD_ALT) != 0 || hasAltDown()) result.add("Alt");
        if ((flags & GLFW.GLFW_MOD_SUPER) != 0) result.add("Super");
        return result;
    }

    private static int coordinate(double value) { return (int) Math.floor(value); }
    private static String button(int index) { return InputConstants.Type.MOUSE.getOrCreate(index).getName(); }

    @Override public void mouseMoved(double x, double y) {
        if (input != null) input.position(coordinate(x), coordinate(y));
        super.mouseMoved(x, y);
    }

    @Override public boolean mouseClicked(double x, double y, int button) {
        return input != null && input.down(button(button), button, coordinate(x), coordinate(y), modifiers(0))
                || super.mouseClicked(x, y, button);
    }

    @Override public boolean mouseReleased(double x, double y, int button) {
        return input != null && input.up(button(button), coordinate(x), coordinate(y))
                || super.mouseReleased(x, y, button);
    }

    @Override public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        return input != null && input.drag(button, coordinate(x), coordinate(y))
                || super.mouseDragged(x, y, button, dx, dy);
    }

    @Override public boolean mouseScrolled(double x, double y, double dx, double dy) {
        return input != null && input.wheel(coordinate(x), coordinate(y), dx, dy, modifiers(0))
                || super.mouseScrolled(x, y, dx, dy);
    }

    @Override public void removed() {
        if (input != null) input.cancel();
        input = null;
        super.removed();
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        var gui = display.get();
        input = GuiInput.of(gui);
        boolean active = minecraft.isWindowActive();
        if (focused && !active && input != null) input.cancel();
        focused = active;
        gui.render(new Frame(graphics, mouseX, mouseY, partialTick));
    }

    private record Frame(GuiGraphics getGuiGraphics, int getMouseX, int getMouseY, float getPartialTick)
            implements RenderFrame {
        @Override public int getScreenWidth() { return getGuiGraphics.guiWidth(); }
        @Override public int getScreenHeight() { return getGuiGraphics.guiHeight(); }
    }
}

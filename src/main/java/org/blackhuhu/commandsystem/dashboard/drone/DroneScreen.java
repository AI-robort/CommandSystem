package org.blackhuhu.commandsystem.dashboard.drone;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.dashboard.drone.DroneView;
import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.sub_system.html.HtmlRegistry;
import org.blackhuhu.commandsystem.api.sub_system.html.file.ScreenPageSource;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import org.blackhuhu.commandsystem.register_list.AutoRegistryHandler;
import org.lwjgl.glfw.GLFW;

import java.util.List;
import java.util.function.BooleanSupplier;

/** 会话拥有页面，切换前台只影响输入。屏幕和页面在同一次进入期间都不重建。 */
public final class DroneScreen extends Screen {
    @ScreenPageSource.Register
    public static final ScreenPageSource PAGE = () -> DroneView.PAGE;

    private record Binding(String packKey, ScreenPageSource source, int guiVmId) implements DroneView.MainPage {}

    private final DroneView owner;
    private final GuiVM vm;
    private final DroneView.MainPage page;
    private final BooleanSupplier valid;
    private boolean closed;

    public DroneView.MainPage page() { return page; }

    public static DroneScreen create(DroneView owner, String pack, Vec3 home,
                                     DataObject keybindings, BooleanSupplier valid) {
        var empty = AutoRegistryHandler.createDataObjects().builder().build();
        var initial = empty.with("pack", pack).with("x", home.x).with("y", home.y).with("z", home.z);
        var data = empty.with("html", empty.with("path", PAGE.entryPath()).with("data", initial))
                .with(GuiVM.KEYBINDINGS, keybindings);
        return new DroneScreen(owner, pack, valid, DatabaseNetwork.ClientEvents.gui().create(List.of(HtmlRegistry.KEY), data));
    }

    private DroneScreen(DroneView owner, String pack, BooleanSupplier valid, GuiVM vm) {
        super(Component.translatable("screen.commandsystem.drone"));
        this.owner = owner;
        this.valid = valid;
        this.vm = vm;
        page = new Binding(pack, PAGE, vm.id());
    }

    @Override protected void init() {
        if (!closed) addRenderableOnly(vm);
    }

    @Override public void render(GuiGraphics graphics, int x, int y, float tick) {
        // 网络包可以先于主线程下一轮 tick 更换文件根。旧屏幕不能再调起一次 HTML 更新。
        if (!closed && valid.getAsBoolean() && owner.phase() == DroneView.Phase.ACTIVE) super.render(graphics, x, y, tick);
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override public void renderBackground(GuiGraphics graphics, int x, int y, float tick) {}

    @Override public void removed() {
        // 背包等界面临时占用前台时保留页面，但收回手势和待确认的短按。
        if (!closed) vm.setFocused(false);
        super.removed();
    }

    @Override public void onClose() {
        if (!closed) owner.exit();
    }

    public void release() {
        if (closed) return;
        closed = true;
        vm.close();
    }

    @Override public boolean keyPressed(int key, int scan, int modifiers) {
        if (closed) return false;
        if (DroneKeys.TOGGLE.matches(key, scan)) {
            DroneKeys.closeWithKey();
            return true;
        }
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            onClose();
            return true;
        }
        if (vm.keyPressed(key, scan, modifiers)) return true;
        if (minecraft.options.keyInventory.matches(key, scan)) {
            minecraft.setScreen(new InventoryScreen(minecraft.player));
            return true;
        }
        return super.keyPressed(key, scan, modifiers);
    }

    @Override public boolean keyReleased(int key, int scan, int modifiers) {
        if (DroneKeys.TOGGLE.matches(key, scan)) return true;
        return !closed && vm.keyReleased(key, scan, modifiers);
    }

    @Override public boolean charTyped(char ch, int modifiers) {
        return !closed && vm.charTyped(ch, modifiers);
    }

    @Override public void mouseMoved(double x, double y) {
        if (!closed) vm.mouseMoved(x, y);
    }

    @Override public boolean mouseClicked(double x, double y, int button) {
        if (closed) return false;
        if (DroneKeys.TOGGLE.matchesMouse(button)) {
            DroneKeys.toggle();
            return true;
        }
        return vm.mouseClicked(x, y, button);
    }

    @Override public boolean mouseReleased(double x, double y, int button) {
        return !closed && vm.mouseReleased(x, y, button);
    }

    @Override public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        return !closed && vm.mouseDragged(x, y, button, dx, dy);
    }

    @Override public boolean mouseScrolled(double x, double y, double dx, double dy) {
        return !closed && (vm.mouseScrolled(x, y, dx, dy) || owner.zoom(dy));
    }
}

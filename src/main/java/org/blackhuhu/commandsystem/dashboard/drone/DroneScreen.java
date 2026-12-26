package org.blackhuhu.commandsystem.dashboard.drone;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.network.chat.Component;
import org.blackhuhu.commandsystem.api.subsystem.drone.DroneView;
import org.blackhuhu.commandsystem.api.subsystem.drone.DroneView.Pose;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.backend.ClientBackend;
import org.blackhuhu.commandsystem.register_list.DroneKeyRegister;
import org.lwjgl.glfw.GLFW;

import java.util.HashSet;
import java.util.Set;

/** 透明、不暂停游戏的操作宿主。按键只发玩家指令，不直接更改姿态、区块或玩家输入。 */
public final class DroneScreen extends Screen {
    private final Set<Integer> down = new HashSet<>();
    private final Set<Integer> pressed = new HashSet<>();

    DroneScreen() { super(Component.translatable("screen.commandsystem.drone")); }

    public static void command(String text) {
        var game = Minecraft.getInstance();
        var player = game.player;
        if (player == null || game.level == null) return;
        ClientBackend.getInstance().function((CallIdentity.PlayerIdentity) player::getUUID, text)
                .thenAcceptAsync(result -> {
                    if (game.player != player || !text.equals(DroneView.ENTER)) return;
                    String error = result.get("errorCode").map(v -> v.toJava(String.class)).orElse(null);
                    if (error == null || error.equals("CANCELLED")) return;
                    boolean choose = error.equals("NO_ACCOUNT") || error.equals("PACK_REQUIRED");
                    player.displayClientMessage(Component.translatable(choose ? "screen.commandsystem.drone.choose"
                            : "screen.commandsystem.drone.failed", error), true);
                }, game);
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override public void renderBackground(GuiGraphics graphics, int x, int y, float tick) {}
    @Override public void removed() {
        down.clear();
        pressed.clear();
        super.removed();
    }

    @Override public void onClose() {
        if (minecraft.screen == this) command(DroneView.EXIT);
    }

    @Override public boolean keyPressed(int key, int scan, int modifiers) {
        if (DroneKeyRegister.matches(key, scan)) {
            if (DroneKeyRegister.press()) onClose();
            return true;
        }
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            onClose();
            return true;
        }
        if (minecraft.options.keyInventory.matches(key, scan)) {
            minecraft.setScreen(new InventoryScreen(minecraft.player));
            return true;
        }
        if (down.add(key)) pressed.add(key);
        return true;
    }

    @Override public boolean keyReleased(int key, int scan, int modifiers) {
        if (DroneKeyRegister.matches(key, scan)) DroneKeyRegister.release();
        down.remove(key);
        return true;
    }

    @Override public boolean mouseClicked(double x, double y, int button) {
        if (DroneKeyRegister.matchesMouse(button)) onClose();
        return true;
    }

    private int held(KeyMapping binding) { return held(binding.getKey().getValue()); }
    private int held(int key) { return down.contains(key) || pressed.contains(key) ? 1 : 0; }

    void drive(Pose pose, boolean canMove) {
        if (!minecraft.isWindowActive()) down.clear();
        if (down.isEmpty() && pressed.isEmpty()) return;
        // 同一游戏刻内按下又松开的短按也推进一次，等待区块时不堆积移动指令。
        var options = minecraft.options;
        int forward = held(options.keyUp) - held(options.keyDown);
        int right = held(options.keyRight) - held(options.keyLeft);
        int up = held(options.keyJump) - held(options.keyShift);
        int turn = held(GLFW.GLFW_KEY_RIGHT) - held(GLFW.GLFW_KEY_LEFT);
        int pitch = held(GLFW.GLFW_KEY_DOWN) - held(GLFW.GLFW_KEY_UP);
        pressed.clear();
        double yaw = pose.yaw() + turn * 4;
        double tilt = Math.clamp(pose.pitch() + pitch * 2, Pose.MIN_PITCH, Pose.MAX_PITCH);
        // 手动输入接管当前朝向。达到俯角边界后仍能同时左右转向。
        if (turn != 0 || tilt != pose.pitch()) command("drone look " + yaw + " " + tilt);
        if (!canMove) return;
        if (forward == 0 && right == 0 && up == 0) return;
        // 长按每刻走 0.8 格，刻间由相机统一插值。保留同刻按下又释放的短按距离。
        boolean tap = down.isEmpty();
        double scale = (tap ? 1.6 : 0.8) / Math.sqrt(forward * forward + right * right + up * up);
        double radians = Math.toRadians(yaw);
        double dx = -Math.sin(radians) * forward - Math.cos(radians) * right;
        double dz = Math.cos(radians) * forward - Math.sin(radians) * right;
        command("drone move " + dx * scale + " " + up * scale + " " + dz * scale + (tap ? " 100" : " 50"));
    }
}

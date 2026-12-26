package org.blackhuhu.commandsystem.register_list;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import net.neoforged.neoforge.common.util.Lazy;
import org.blackhuhu.commandsystem.Commandsystem;
import org.lwjgl.glfw.GLFW;

@EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
public final class DroneKeyRegister {
    private static final Lazy<KeyMapping> TOGGLE = Lazy.of(() -> new KeyMapping("key.commandsystem.drone",
            KeyConflictContext.IN_GAME, InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_V, "key.categories.commandsystem"));
    private static boolean held;

    private DroneKeyRegister() {}

    @SubscribeEvent
    private static void register(RegisterKeyMappingsEvent event) { event.register(TOGGLE.get()); }

    public static boolean matches(int key, int scan) { return TOGGLE.get().matches(key, scan); }
    public static boolean matchesMouse(int button) { return TOGGLE.get().matchesMouse(button); }

    public static boolean press() {
        if (held) return false;
        held = true;
        return true;
    }

    public static void release() { held = false; }

    /** 合并同一轮的重复按键，避免打开屏幕后由同一次长按立即退出。 */
    public static boolean clicked(Minecraft game) {
        var mapping = TOGGLE.get();
        var key = mapping.getKey();
        if (held && (mapping.isUnbound() || key.getType() != InputConstants.Type.KEYSYM
                || !InputConstants.isKeyDown(game.getWindow().getWindow(), key.getValue()))) held = false;
        boolean clicked = false;
        while (mapping.consumeClick()) clicked = true;
        return clicked && game.player != null && game.level != null && game.screen == null
                && game.getOverlay() == null && press();
    }
}

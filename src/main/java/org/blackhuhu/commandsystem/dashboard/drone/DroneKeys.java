package org.blackhuhu.commandsystem.dashboard.drone;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.dashboard.drone.DroneView;
import org.lwjgl.glfw.GLFW;

@EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
public final class DroneKeys {
    static final KeyMapping TOGGLE = new KeyMapping("key.commandsystem.drone", KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_V, "key.categories.commandsystem");
    private static boolean held;

    private DroneKeys() {}

    @SubscribeEvent public static void keys(RegisterKeyMappingsEvent event) { event.register(TOGGLE); }

    static void closeWithKey() {
        if (held) return;
        held = true;
        toggle();
    }

    @SubscribeEvent public static void tick(ClientTickEvent.Post event) {
        var game = Minecraft.getInstance();
        if (!game.isRunning()) return;
        var key = TOGGLE.getKey();
        if (held && (TOGGLE.isUnbound() || key.getType() != InputConstants.Type.KEYSYM
                || !InputConstants.isKeyDown(game.getWindow().getWindow(), key.getValue()))) held = false;
        boolean clicked = false;
        while (TOGGLE.consumeClick()) clicked = true;
        if (clicked && !held && game.player != null && game.level != null && game.getOverlay() == null
                && (game.screen == null || game.screen instanceof DroneScreen)) {
            held = true;
            toggle();
        }
    }

    static void toggle() {
        DatabaseNetwork.clientBackend().execute(DroneView.TOGGLE);
    }

    @SubscribeEvent public static void logout(ClientPlayerNetworkEvent.LoggingOut event) {
        held = false;
    }
}

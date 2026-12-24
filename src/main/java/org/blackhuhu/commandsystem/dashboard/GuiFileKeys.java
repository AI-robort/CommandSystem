package org.blackhuhu.commandsystem.dashboard;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import net.neoforged.neoforge.common.util.Lazy;
import org.blackhuhu.commandsystem.Commandsystem;
import org.lwjgl.glfw.GLFW;

@EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
public final class GuiFileKeys {
    private static final Lazy<KeyMapping> OPEN = Lazy.of(() -> new KeyMapping("key.commandsystem.gui_file",
            KeyConflictContext.IN_GAME, InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_G, "key.categories.commandsystem"));
    private static final Lazy<KeyMapping> PREVIEW = Lazy.of(() -> new KeyMapping("key.commandsystem.html_preview",
            KeyConflictContext.IN_GAME, InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_H, "key.categories.commandsystem"));

    private GuiFileKeys() {}

    @SubscribeEvent
    private static void register(RegisterKeyMappingsEvent event) {
        event.register(OPEN.get());
        event.register(PREVIEW.get());
    }

    @SubscribeEvent
    private static void tick(ClientTickEvent.Post event) {
        var game = Minecraft.getInstance();
        while (PREVIEW.get().consumeClick()) {
            if (game.player != null && game.screen == null && game.getOverlay() == null)
                game.setScreen(new HtmlPreviewScreen());
        }
        while (OPEN.get().consumeClick()) {
            if (game.player != null && game.screen == null && game.getOverlay() == null)
                game.setScreen(new GuiFileScreen());
        }
    }
}

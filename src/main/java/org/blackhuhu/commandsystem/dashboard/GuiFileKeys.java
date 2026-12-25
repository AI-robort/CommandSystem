package org.blackhuhu.commandsystem.dashboard;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import net.neoforged.neoforge.common.util.Lazy;
import net.neoforged.neoforge.event.GameShuttingDownEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.gui_vm.GuiRegistryImpl;
import org.lwjgl.glfw.GLFW;

@EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
public final class GuiFileKeys {
    private static final Lazy<KeyMapping> OPEN = Lazy.of(() -> new KeyMapping("key.commandsystem.gui_file",
            KeyConflictContext.IN_GAME, InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_G, "key.categories.commandsystem"));
    private static final Lazy<KeyMapping> SELECTOR = Lazy.of(() -> new KeyMapping("key.commandsystem.html_preview",
            KeyConflictContext.IN_GAME, InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_H, "key.categories.commandsystem"));

    private GuiFileKeys() {}

    static boolean matchesSelector(int key, int scan) { return SELECTOR.get().matches(key, scan); }
    static boolean matchesFile(int key, int scan) { return OPEN.get().matches(key, scan); }

    @SubscribeEvent
    private static void background(RenderFrameEvent.Pre event) {
        if (GuiFileScreen.gui == null && ControlPackScreen.gui == null) return;
        var game = Minecraft.getInstance();
        var window = game.getWindow();
        int width = window.getGuiScaledWidth(), height = window.getGuiScaledHeight();
        boolean visible = game.getOverlay() == null;
        GuiFileScreen.gui = GuiRegistryImpl.Lifecycle.retain(GuiFileScreen.gui,
                visible && game.screen instanceof GuiFileScreen, width, height);
        ControlPackScreen.gui = GuiRegistryImpl.Lifecycle.retain(ControlPackScreen.gui,
                visible && game.screen instanceof ControlPackScreen, width, height);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    private static void logout(ClientPlayerNetworkEvent.LoggingOut event) { release(); }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    private static void shutdown(GameShuttingDownEvent event) { release(); }

    private static void release() {
        var selector = ControlPackScreen.gui;
        var file = GuiFileScreen.gui;
        ControlPackScreen.gui = GuiFileScreen.gui = null;
        try { close(selector); }
        finally { close(file); }
    }

    private static void close(GuiVM gui) {
        if (gui instanceof AutoCloseable resource) {
            try { resource.close(); }
            catch (Exception failure) { throw new IllegalStateException("关闭常驻界面失败", failure); }
        }
    }

    @SubscribeEvent
    private static void register(RegisterKeyMappingsEvent event) {
        event.register(OPEN.get());
        event.register(SELECTOR.get());
    }

    @SubscribeEvent
    private static void tick(ClientTickEvent.Post event) {
        var game = Minecraft.getInstance();
        while (SELECTOR.get().consumeClick()) {
            if (game.player != null && game.screen == null && game.getOverlay() == null)
                game.setScreen(new ControlPackScreen());
        }
        while (OPEN.get().consumeClick()) {
            if (game.player != null && game.screen == null && game.getOverlay() == null)
                game.setScreen(new GuiFileScreen());
        }
    }
}

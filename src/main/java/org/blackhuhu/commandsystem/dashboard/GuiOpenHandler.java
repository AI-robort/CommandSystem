package org.blackhuhu.commandsystem.dashboard;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.logging.LogUtils;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.auto_register.command_system.CustomGuiSettingFiles;
import org.blackhuhu.commandsystem.subsystem.database.DatabasePaths;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/** 客户端按键只负责从游戏中打开页面。界面打开后的输入由 Screen 接收。 */
@EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
public final class GuiOpenHandler {
    static final KeyMapping OPEN = new KeyMapping("key.commandsystem.control_packs", KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_H, "key.categories.commandsystem");

    private static boolean waitForRelease;
    private static String entry = CustomGuiSettingFiles.ENTRY;

    static String page() { return CustomGuiSettingFiles.directory() + entry; }

    private GuiOpenHandler() {}

    static boolean keyHeld(Minecraft client) {
        var key = OPEN.getKey();
        return key.getType() == InputConstants.Type.KEYSYM && !OPEN.isUnbound()
                && InputConstants.isKeyDown(client.getWindow().getWindow(), key.getValue());
    }

    static void closingWithKey() {
        waitForRelease = true;
    }

    @SubscribeEvent
    private static void registerKeys(RegisterKeyMappingsEvent event) {
        event.register(OPEN);
    }

    @SubscribeEvent
    private static void tick(ClientTickEvent.Post event) {
        var client = Minecraft.getInstance();
        // 屏幕收到第二次按下并关闭后，系统的按键重复事件仍会进入游戏。
        if (waitForRelease && !keyHeld(client)) waitForRelease = false;
        boolean requested = false;
        while (OPEN.consumeClick()) requested = true;
        if (!requested || waitForRelease || client.player == null || client.level == null
                || client.screen != null || client.getOverlay() != null) return;
        client.setScreen(new ControlPackScreen());
    }

    /** 首次启动放入可编辑示例。已有入口视作用户页面，保留整套文件。 */
    @SubscribeEvent
    private static void setup(FMLClientSetupEvent event) {
        Path root = DatabasePaths.root();
        Path directory = root.resolve(CustomGuiSettingFiles.directory());
        try {
            DatabasePaths.requireDirectory(root);
            DatabasePaths.requireDirectory(directory);
            Path main = directory.resolve(CustomGuiSettingFiles.ENTRY);
            if (Files.exists(main, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isRegularFile(main, LinkOption.NOFOLLOW_LINKS) || Files.size(main) > 65536) return;
                String previous = Files.readString(main);
                // 旧版演示页可能已被玩家用于试排版。保留原件，另装选包页。
                if (!previous.contains("可用的控制包将在这里显示。") || !previous.contains("试着修改 main.html")) return;
                entry = "packs.html";
            }
            install(directory, "packs.css", "packs.css");
            install(directory, CustomGuiSettingFiles.ENTRY, entry);
        } catch (IOException error) {
            LogUtils.getLogger().warn("无法安装控制包选择页示例 {}", directory, error);
        }
    }

    private static void install(Path directory, String name, String destination) throws IOException {
        String resource = "/defaults/" + CustomGuiSettingFiles.DIRECTORY + "/" + name;
        try (var source = GuiOpenHandler.class.getResourceAsStream(resource)) {
            if (source == null) throw new IOException("缺少页面资源 " + resource);
            Files.copy(source, directory.resolve(destination));
        } catch (FileAlreadyExistsException existing) {
            // 保留用户已修改的文件。
        }
    }
}

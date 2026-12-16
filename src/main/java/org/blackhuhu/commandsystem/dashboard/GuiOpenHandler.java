package org.blackhuhu.commandsystem.dashboard;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.logging.LogUtils;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.auto_register.custom_gui_setting.CustomGuiSettingFiles;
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

    /** 新项目先安装默认入口。已有配置包括用户显式写入的空表都不覆盖。 */
    public static void installProject() {
        DatabasePaths.initialize(java.util.List.of());
        try (var in = GuiOpenHandler.class.getResourceAsStream("/defaults/build.json")) {
            Files.copy(java.util.Objects.requireNonNull(in), DatabasePaths.root().resolve(
                    org.blackhuhu.commandsystem.api.database.command_system.build_config.Build.FILE_NAME));
        } catch (FileAlreadyExistsException existing) {
            // 用户配置优先。
        } catch (IOException failure) {
            LogUtils.getLogger().warn("无法安装本地构建入口", failure);
        }
    }

    /** 首次启动放入可编辑示例。已有入口视作用户页面，保留整套文件。 */
    public static void installDefaults() {
        Path root = DatabasePaths.root();
        Path directory = CustomGuiSettingFiles.directory();
        try {
            DatabasePaths.requireDirectory(root);
            DatabasePaths.requireDirectory(directory);
            Path main = directory.resolve(CustomGuiSettingFiles.ENTRY);
            String entry = CustomGuiSettingFiles.ENTRY;
            boolean existing = Files.exists(main, LinkOption.NOFOLLOW_LINKS);
            if (existing && Files.isRegularFile(main,LinkOption.NOFOLLOW_LINKS) && Files.size(main) <= 65536) {
                String previous = Files.readString(main);
                if (previous.contains("可用的控制包将在这里显示。") && previous.contains("试着修改 main.html"))
                    entry = "packs.html";
            }
            if (!existing || !entry.equals(CustomGuiSettingFiles.ENTRY)) {
                install(directory, "packs.css", "packs.css");
                install(directory, CustomGuiSettingFiles.ENTRY, entry);
            }
            install(directory, entry.equals("packs.html") ? "packs.json" : "gui.json", "gui.json");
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

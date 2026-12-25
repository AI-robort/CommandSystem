package org.blackhuhu.commandsystem.database;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.lifecycle.FMLConstructModEvent;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.event.GameShuttingDownEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.database.annotation.RegisterDefaultFile;
import org.blackhuhu.commandsystem.api.database.registry.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.subsystem.file_save.Config;
import org.blackhuhu.commandsystem.api.subsystem.file_save.ConfigWriter;
import org.blackhuhu.commandsystem.api.subsystem.file_save.RegisterFileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDatabase;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Optional;

/** 只装入独立游戏检查。用测试 TOML 触发真实保存事件，正式模组没有这份配置。 */
@EventBusSubscriber(modid = Commandsystem.MODID)
public final class DefaultFileGameCheck {
    private static final boolean CLIENT = FMLEnvironment.dist == Dist.CLIENT;
    private static final Path ROOT = FMLPaths.CONFIGDIR.get().resolve("command_system");
    private static final Path REPORT = Path.of("default-files-check.txt");
    private static final Path PAGE = ROOT.resolve("builtin/commandsystem_starter/ui/pages/main.html");
    private static final Path MISSING = ROOT.resolve("builtin/commandsystem_starter/definitions/tech.json");
    private static ModConfigSpec spec;
    private static volatile int logins;
    private static volatile boolean verified;

    @SubscribeEvent
    public static void config(FMLConstructModEvent event) {
        String marker = CLIENT ? "commandsystem.backendCheck" : "commandsystem.backendServerCheck";
        check(System.getProperty(marker) != null && ROOT.startsWith(Path.of("").toAbsolutePath()), "需要独立游戏目录");
        var builder = new ModConfigSpec.Builder();
        builder.define("verifyDefaults", true);
        spec = builder.build();
        ModList.get().getModContainerById(Commandsystem.MODID).orElseThrow().registerConfig(
                CLIENT ? ModConfig.Type.CLIENT : ModConfig.Type.COMMON, spec, "default-file-check.toml");
    }

    @RegisterDatabase("root_file") @Version("1")
    public static class Parent implements DataStorage, Config {
        int calls;
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
        @Override @RegisterDefaultFile public void create(ConfigWriter writer) {
            check(writer.side() == Side.current(), "回调线程与本端不符");
            calls++;
        }
    }

    @RegisterFileModule("default_probe") @Version("1")
    public static final class Child extends Parent implements FileModule {
        @Override public Optional<File> resolve(String request) { return Optional.empty(); }
        @Override public void create(ConfigWriter writer) {
            super.create(writer);
            check(writer.get("starter").get("layers").isPresent() == (writer.side() == Side.CLIENT),
                    "公共文件配置串端");
            writer.build("probe/" + writer.side().directory(), ResourceLocation.parse("commandsystem:control_pack/starter/build.json"));
        }
    }

    private static void verify(DatabaseRegistry registry, Side side, int calls) throws IOException {
        var root = registry.storages().get(List.of("root_file"));
        var child = registry.storages().get(List.of("root_file", "default_probe"));
        int parentCalls = ((Parent) root.get()).calls;
        int childCalls = ((Child) child.get()).calls;
        check(parentCalls == calls && childCalls == calls,
                side + " expected " + calls + " callbacks, got parent=" + parentCalls + " child=" + childCalls);
        check(root.children(Config.class).contains(child.get()), "children 未返回真实实例");
        check(registry.storages().containsKey(List.of("build")) && Files.isDirectory(ROOT.resolve("components")),
                "顶层 build 未构建公共目录");
        String own = Files.readString(ROOT.resolve("probe/" + side.directory() + "/build.json"));
        check(own.contains("packinfo"), "子目录模板未复制");
        check(Files.notExists(ROOT.resolve("build.json")), "资源根清单不应写入配置目录");
        check(Files.isRegularFile(ROOT.resolve("custom_gui_setting/gui.json")) == CLIENT, "选择页复制错误");
        check(Files.isRegularFile(PAGE) && Files.size(MISSING) > 0, "默认控制包不完整");
        check(Files.notExists(ROOT.resolve("custom/commandsystem_starter")), "默认控制包污染了 custom");
    }

    private static void save() throws IOException {
        Files.writeString(PAGE, "user edit");
        Files.delete(MISSING);
        spec.save();
    }

    private static void afterSave(DatabaseRegistry registry, Side side) throws IOException {
        verify(registry, side, 2);
        check(Files.readString(PAGE).equals("user edit"), "配置保存覆盖了用户编辑");
        verified = true;
        log(side + " initial defaults, config save, missing file restored, user edit preserved");
    }

    @SubscribeEvent
    public static void server(ServerStartedEvent event) throws IOException {
        verify(ServerAccountManager.getInstance().getRegistry(), Side.SERVER, 1);
        if (!CLIENT) save();
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void serverTick(ServerTickEvent.Post event) throws IOException {
        if (CLIENT || verified) return;
        var registry = ServerAccountManager.getInstance().getRegistry();
        afterSave(registry, Side.SERVER);
        Files.delete(MISSING);
        var server = event.getServer();
        server.reloadResources(server.getPackRepository().getSelectedIds()).join();
        verify(registry, Side.SERVER, 3);
        check(Files.readString(PAGE).equals("user edit"), "数据包重载覆盖了用户编辑");
        log("Full datapack reload built once and restored the missing file");
        log("PASS");
    }

    @SubscribeEvent
    public static void login(PlayerEvent.PlayerLoggedInEvent event) throws IOException {
        if (!CLIENT || event.getEntity().level().isClientSide()) return;
        verify(ServerAccountManager.getInstance().getRegistry(), Side.SERVER, 1);
        check(verified && Files.readString(PAGE).equals("user edit"), "进入世界时覆盖了客户端数据");
        log("Integrated server " + ++logins + " built once, login did not rebuild");
    }

    @EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
    public static final class Client {
        private static boolean saved;

        @SubscribeEvent(priority = EventPriority.HIGHEST)
        public static void ready(ClientTickEvent.Post event) throws IOException {
            var game = Minecraft.getInstance();
            if (saved || !(game.screen instanceof TitleScreen) || game.getOverlay() != null) return;
            verify(ClientManager.getInstance().getRegistry(), Side.CLIENT, 1);
            saved = true;
            save();
        }

        @SubscribeEvent(priority = EventPriority.LOW)
        public static void checkSave(ClientTickEvent.Post event) throws IOException {
            if (saved && !verified) afterSave(ClientManager.getInstance().getRegistry(), Side.CLIENT);
        }

        @SubscribeEvent(priority = EventPriority.HIGHEST)
        public static void shutdown(GameShuttingDownEvent event) throws IOException {
            check(logins == 2, "未完成两次单人世界登录");
            verify(ClientManager.getInstance().getRegistry(), Side.CLIENT, 2);
            log("Client remained at two rounds after both logins");
            log("PASS");
        }
    }

    private static void log(String line) throws IOException {
        Files.writeString(REPORT, line + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}

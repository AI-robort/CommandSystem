package org.blackhuhu.commandsystem.database;

import net.minecraft.server.MinecraftServer;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.subsystem.file_save.Config;
import org.blackhuhu.commandsystem.api.subsystem.file_save.ConfigWriter;
import org.blackhuhu.commandsystem.api.subsystem.file_save.RegisterFileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity.PlayerIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/** 只在隔离的游戏测试世界装配。两端用同一请求验证不同胜出类和真实根目录。 */
@Version("1.9") @RegisterFileModule("probe")
public class FileModuleGameCheck implements FileModule, Config {
    private static int clientLoads;
    private static int serverLoads;
    private static int serverChecks;
    private static final Path ROOT = Path.of("config/command_system");

    @Override public void create(ConfigWriter writer) {
        if (writer.side() == Side.CLIENT) {
            if (!(this instanceof Local)) throw new AssertionError("错误的客户端配置版本");
            clientLoads++;
        } else serverLoads++;
    }

    static void title(boolean reloaded) throws IOException {
        Path page = ROOT.resolve("custom_gui_setting/packs.html");
        Path css = ROOT.resolve("custom_gui_setting/packs.css");
        if (clientLoads != (reloaded ? 2 : 1) || serverLoads != 0
                || !Files.isRegularFile(ROOT.resolve("custom_gui_setting/gui.json"))
                || !Files.readString(css).contains("#selector"))
            throw new AssertionError("标题界面的配置阶段错误 " + clientLoads + "/" + serverLoads);
        if (!reloaded) {
            if (!Files.readString(page).contains("packs.css")) throw new AssertionError("页面未按原文复制");
            Files.writeString(page, "user-edited");
            Files.delete(css);
        } else if (!Files.readString(page).equals("user-edited")) {
            throw new AssertionError("资源重载覆盖了用户编辑");
        }
    }

    /** 仅由独立 GameTest 调用。走 Minecraft 的实际全服重载通知。 */
    static CompletableFuture<Void> reload(MinecraftServer server) {
        Path addon = ROOT.resolve("custom/addoncheck_blue");
        Path gui = addon.resolve("ui.json");
        Path tech = addon.resolve("tech.json");
        String edit = "{\"source\":\"edited-on-server\"}";
        try {
            Files.writeString(gui, edit);
            Files.delete(tech);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
        return server.reloadResources(server.getPackRepository().getSelectedIds()).thenRun(() -> {
            try {
                if (serverLoads != 2 || !Files.readString(gui).equals(edit) || !Files.isRegularFile(tech))
                    throw new AssertionError("数据包重载没有按清单补缺或重复执行了配置回调");
            } catch (IOException error) {
                throw new UncheckedIOException(error);
            }
        });
    }
    @Override public Optional<File> resolve(String request) {
        return Optional.of(new File("probe-server", request));
    }

    @Version("1.10") @RegisterFileModule(value = "probe", side = Side.CLIENT)
    public static final class Local extends FileModuleGameCheck {
        @Override public Optional<File> resolve(String request) {
            return Optional.of(new File("probe-client", request));
        }
    }

    @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
    @Override public boolean release(String key) { return false; }
    @Override public void saveOnRelease() {}

    static CompletableFuture<Void> client() {
        var db = ClientManager.getInstance();
        return read(db.getPlayerAccount(), "client", input -> db.call("root_file", input));
    }

    static CompletableFuture<Void> server(PlayerIdentity player) {
        var db = ServerAccountManager.getInstance();
        if (serverLoads != ++serverChecks) throw new AssertionError("服务端配置回调次数错误 " + serverLoads);
        return read(db.getDataTable(db.getAccountUuid(player)), "server", input -> db.call(player, "root_file", input));
    }

    private static CompletableFuture<Void> read(DataTable table, String side, Function<DataObject, DataHandle> issue) {
        FileRegistry registry = table.fileRegistry();
        if (!registry.has("probe") || table.has("probe", FileModule.class))
            throw new AssertionError("文件模块的注册表归属错误");
        if (!registry.has("build") || !Files.isDirectory(ROOT.resolve("components"))
                || !Files.isRegularFile(ROOT.resolve("custom/commandsystem_starter/ui/pages/main.html"))
                || !Files.isRegularFile(ROOT.resolve("custom/addoncheck_blue/build.json"))
                || Files.exists(ROOT.resolve("custom/commandsystem_probe")))
            throw new AssertionError("缺少自动写盘的默认文件或错误复制了关闭副本的包");
        var path = Path.of("config/command_system", "probe-" + side, "theme.json");
        try {
            Files.createDirectories(path.getParent());
            Files.writeString(path, "{\"side\":\"" + side + "\"}");
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
        var input = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("request", "probe/theme.json"));
        var handle = issue.apply(input);
        if (table.getInstance().stream().anyMatch(FileModule.class::isInstance))
            throw new AssertionError("签发句柄提前加载了文件模块");
        return handle.get("read", null).thenAccept(result -> {
            if (!side.equals(result.get("side").orElseThrow(() ->
                    new AssertionError("文件读取失败 " + result.values().keySet())).toJava(String.class)))
                throw new AssertionError("文件模块分端选版错误 " + side);
            System.out.println("FileModuleGameCheck passed " + side + " " + path);
        }).thenCompose(done -> issue.apply(new org.blackhuhu.commandsystem.util.data_object.DataObject(
                Map.of("request", "build.json"))).get("read", null)).thenAccept(manifest -> {
            if (manifest.get("directories").isEmpty()) throw new AssertionError("root_file 未返回根清单");
        }).toCompletableFuture();
    }
}

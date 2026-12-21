package org.blackhuhu.commandsystem.database;

import org.blackhuhu.commandsystem.api.database.table.DataTable;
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
public class FileModuleGameCheck implements FileModule {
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
        return read(db.getDataTable(db.getAccountUuid(player)), "server", input -> db.call(player, "root_file", input));
    }

    private static CompletableFuture<Void> read(DataTable table, String side, Function<DataObject, DataHandle> issue) {
        FileRegistry registry = table.fileRegistry();
        if (!registry.has("probe") || table.has("probe", FileModule.class))
            throw new AssertionError("文件模块的注册表归属错误");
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
        }).toCompletableFuture();
    }
}

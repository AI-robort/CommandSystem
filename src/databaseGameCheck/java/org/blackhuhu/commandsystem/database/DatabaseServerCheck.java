package org.blackhuhu.commandsystem.database;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity.PlayerIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity.SystemIdentity;
import org.blackhuhu.commandsystem.database.server.AccountSavedData;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/** 物理服务端没有客户端类。使用游戏自带的测试场地，在实际服务端 tick 中验证注册和桥调用。 */
@GameTestHolder
@PrefixGameTestTemplate(false)
public final class DatabaseServerCheck {
    // GameTestServer 连续推进 tick，默认 100 tick 有时仅几十毫秒，需等后台文件读取和烘焙完成。
    @GameTest(template = "village/plains/houses/plains_small_house_1", timeoutTicks = 5000)
    public static void databaseServer(GameTestHelper test) {
        org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.ServerAccountManager server =
                ServerAccountManager.getInstance();
        test.assertTrue(server == ServerAccountManager.getInstance(), "当前服务端应只有一个管理器");
        StorageStartupGameCheck.verifyDedicated();
        try {
            ClientManager.getInstance();
            test.fail("独立服务端不能启动客户端管理器");
        } catch (IllegalStateException expected) {}
        UUID id = UUID.randomUUID();
        PlayerIdentity player = () -> id;
        test.assertTrue(server.createAccount(player), "创建账号失败");
        var data = test.getLevel().getServer().overworld().getDataStorage();
        var saved = data.computeIfAbsent(AccountSavedData.FACTORY, AccountSavedData.NAME);
        data.save();
        test.assertTrue(!saved.isDirty(), "账号绑定首次保存后应已置净");
        test.assertTrue(server.call(player, "test:warmup", null).getBridges().isEmpty(), "注册了客户端句柄");
        test.assertTrue(!server.getSystemAccount().has("commandsystem:gestures",
                org.blackhuhu.commandsystem.api.database.storage.DataStorage.class), "注册了客户端存储");
        var handle = ServerAccountManager.getInstance().call(player, "test:counter", null);
        var game = test.getLevel().getServer();
        var file = FileModuleGameCheck.server(player)
                .thenComposeAsync(done -> FileModuleGameCheck.reload(game), game)
                .thenCompose(done -> ControlPackGameCheck.server(player));
        var baked = server.call(new SystemIdentity() {}, "test:server_bake", null)
                .get("result", null).toCompletableFuture();
        test.assertTrue(handle.getBridges().size() == 2, "缺少公共句柄");
        var result = handle.getBridges().get("read").prepare()
                .thenCompose(ignored -> handle.get("add", null))
                .thenCompose(ignored -> handle.get("read", null)).toCompletableFuture();
        test.succeedWhen(() -> {
            test.assertTrue(result.isDone(), "等待计数器桥");
            test.assertTrue(baked.isDone(), "等待系统烘焙");
            test.assertTrue(file.isDone(), "等待根目录和控制包资源");
            file.join();
            test.assertTrue(baked.join().get("number").orElseThrow().toJava(Long.class) == 7L
                    && TestCounter.serverWarmups.get() == 1, "服务端烘焙结果或执行次数不符");
            test.assertTrue(result.join().get("number").orElseThrow().toJava(Long.class) == 1L, "写入后读取结果不符");
            test.assertTrue(!saved.isDirty(), "本次检查需从账号索引未置脏的状态开始");
            data.save();
            test.assertTrue(WorldStorageCheck.value(saved, server.getAccountUuid(player), "test:counter") == 1,
                    "世界保存没有采集已加载模块");
            try {
                Files.writeString(Path.of(System.getProperty("commandsystem.databaseServerCheck")),
                        "Unique server manager, client absent, COMMON prepare/write/read completed\n"
                                + "STARTUP unbound account ran once, online=0, peer initialized\n"
                                + "FILES root_file loaded the dedicated server module\n"
                                + "BUILD Config once per load, datapack reload restored tech and preserved edited GUI\n"
                                + "BUILD starter and addoncheck copied, local tech read, probe kept resource-only\n"
                                + "PACK server resource lookup and selection passed\n"
                                + "World save captured storage-only change with clean account index\nPASS\n");
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        });
    }
}

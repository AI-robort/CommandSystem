package org.blackhuhu.commandsystem.database;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.blackhuhu.commandsystem.database.AccountGameProbe.*;

@GameTestHolder
@PrefixGameTestTemplate(false)
public final class AccountServerCheck {
    @GameTest(template = "village/plains/houses/plains_small_house_1", timeoutTicks = 400)
    public static void accounts(GameTestHelper test) {
        var server = ServerAccountManager.getInstance();
        UUID id = UUID.randomUUID();
        CallIdentity.PlayerIdentity user = () -> id;
        check(server.createAccount(user), "未创建账号");
        var handle = server.call(user, KEY, null);
        var system = server.call(new CallIdentity.SystemIdentity() {}, KEY, null);
        var result = handle.get("write", number(29)).thenCompose(a -> handle.get("read", null)).thenCompose(a -> {
            check(value(a) == 29 && !flag(a, "system"), "玩家数据错误");
            return system.get("read", null);
        }).toCompletableFuture();
        test.succeedWhen(() -> {
            test.assertTrue(result.isDone(), "等待账号操作");
            check(value(result.join()) == 0 && flag(result.join(), "system"), "系统表串号");
            server.save();
            try {
                Files.writeString(Path.of(System.getProperty("commandsystem.accountServerCheck")),
                        "Dedicated player handle, independent system table, world save\nPASS\n");
            } catch (IOException failure) { throw new UncheckedIOException(failure); }
        });
    }
}

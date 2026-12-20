package org.blackhuhu.commandsystem.backend;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

@GameTestHolder
@PrefixGameTestTemplate(false)
public final class BackendServerCheck {
    @GameTest(template = "village/plains/houses/plains_small_house_1")
    public static void backendServer(GameTestHelper test) {
        org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.ServerBackend server = ServerBackend.getInstance();
        try {
            ClientBackend.getInstance();
            test.fail("独立服出现客户端后端");
        } catch (IllegalStateException expected) {}
        var system = server.function(BackendProbe.SYSTEM, "probe system").toCompletableFuture();
        var cross = server.function(BackendProbe.SYSTEM, "probe focus 2").toCompletableFuture();
        var client = server.function(BackendProbe.SYSTEM, "probe here").toCompletableFuture();
        test.succeedWhen(() -> {
            test.assertTrue(system.isDone() && cross.isDone() && client.isDone(), "等待后端结果");
            test.assertTrue(system.join().get("ok").isPresent(), "系统调用失败");
            test.assertTrue(cross.join().get("errorCode").orElseThrow().toJava(String.class).equals("FORBIDDEN"),
                    "系统调用不能跨端");
            test.assertTrue(client.join().get("errorCode").orElseThrow().toJava(String.class).equals("UNKNOWN_COMMAND"),
                    "不应装配客户端本地方法");
            try {
                Files.writeString(Path.of(System.getProperty("commandsystem.backendServerCheck")),
                        "Dedicated server local system call, client absent, forwarding forbidden\nPASS\n");
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        });
    }
}

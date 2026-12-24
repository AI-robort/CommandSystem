package org.blackhuhu.commandsystem.gui_vm;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.AutoRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.util.data_object.DataObject;
import org.blackhuhu.commandsystem.subsystem.html.HtmlRegistryImpl;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

@GameTestHolder
@PrefixGameTestTemplate(false)
public final class GuiServerCheck {
    @GameTest(template = "village/plains/houses/plains_small_house_1")
    public static void clientOnly(GameTestHelper test) {
        test.assertTrue(AutoRegistry.isReady(), "自动注册没有完成");
        test.assertTrue(!ServerAccountManager.getInstance().getRegistry().fileRegistry().has("custom_gui_setting"),
                "服务端加载了客户端的 HTML 目录模块");
        var input = new DataObject(java.util.Map.of("path", "example.html"));
        var handle = ServerAccountManager.getInstance().call(new CallIdentity.SystemIdentity() {}, "html_instance", input);
        test.assertTrue(handle.getBridges().isEmpty() && "UNKNOWN_HANDLE".equals(
                handle.get("read", null).toCompletableFuture().join().get("errorCode").orElseThrow().toJava(String.class)),
                "独立服务端不应注册 HTML 句柄");
        try {
            HtmlRegistryImpl.getInstance();
            test.fail("独立服务端不应启动 HTML 注册表");
        } catch (IllegalStateException expected) {
            // 同一测试模组包含客户端专属的 HTML 扩展。
        }
        try {
            GuiRegistryImpl.getInstance();
            test.fail("独立服务端不应启动界面注册表");
        } catch (IllegalStateException expected) {
            try {
                Files.writeString(Path.of(System.getProperty("commandsystem.guiCheck")),
                        "Dedicated server finished scanning without a GUI registry, HTML registry or html_instance handle\nPASS\n");
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
            test.succeed();
        }
    }
}

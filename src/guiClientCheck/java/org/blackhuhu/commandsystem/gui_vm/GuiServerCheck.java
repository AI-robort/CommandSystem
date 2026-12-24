package org.blackhuhu.commandsystem.gui_vm;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.AutoRegistry;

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
        try {
            GuiRegistryImpl.getInstance();
            test.fail("独立服务端不应启动界面注册表");
        } catch (IllegalStateException expected) {
            try {
                Files.writeString(Path.of(System.getProperty("commandsystem.guiCheck")),
                        "Dedicated server finished scanning without a GUI registry\nPASS\n");
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
            test.succeed();
        }
    }
}

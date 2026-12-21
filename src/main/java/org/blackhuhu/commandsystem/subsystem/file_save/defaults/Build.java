package org.blackhuhu.commandsystem.subsystem.file_save.defaults;

import net.minecraft.resources.ResourceLocation;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.subsystem.file_save.Config;
import org.blackhuhu.commandsystem.api.subsystem.file_save.ConfigWriter;
import org.blackhuhu.commandsystem.api.subsystem.file_save.RegisterFileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;

import java.io.File;
import java.util.Optional;

/** 根清单只声明公共文件。所有模块的实际写盘走同一个受限写入器。 */
@Version("1.0")
@RegisterFileModule(Build.KEY)
public final class Build implements FileModule, Config {
    public static final String KEY = "build";

    @Override public void create(ConfigWriter writer) {
        writer.build("", ResourceLocation.fromNamespaceAndPath(Commandsystem.MODID, "defaults/build.json"));
    }

    // 根清单直接通过 root_file 请求 build.json，配置入口不对外提供任意路径映射。
    @Override public Optional<File> resolve(String request) { return Optional.empty(); }

    @Override public boolean has(String key, Class<?> type, Class<?>... required) {
        if (key.isBlank() || !type.isInterface()) throw new IllegalArgumentException("需要有效的键和接口");
        for (var contract : required)
            if (!contract.isInterface()) throw new IllegalArgumentException("需要接口类型");
        return false;
    }

    @Override public boolean release(String key) { return false; }
    @Override public void saveOnRelease() {}
}

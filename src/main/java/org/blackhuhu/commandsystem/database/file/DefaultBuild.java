package org.blackhuhu.commandsystem.database.file;

import net.minecraft.resources.ResourceLocation;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.subsystem.file_save.Config;
import org.blackhuhu.commandsystem.api.subsystem.file_save.ConfigWriter;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDatabase;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;

/** 数据库的顶层 build 存储。两端使用同一个资源名，模板由本端资源管理器选择。 */
@Version("1.0")
@RegisterDatabase(DefaultBuild.KEY)
public final class DefaultBuild implements DataStorage, Config {
    public static final String KEY = "build";

    @Override public void create(ConfigWriter writer) {
        writer.build("", ResourceLocation.fromNamespaceAndPath(Commandsystem.MODID, "defaults/build.json"));
    }

    @Override public boolean has(String key, Class<?> type, Class<?>... required) {
        if (key.isBlank() || !type.isInterface()) throw new IllegalArgumentException("需要有效的键和接口");
        for (var contract : required)
            if (!contract.isInterface()) throw new IllegalArgumentException("需要接口类型");
        return false;
    }
}

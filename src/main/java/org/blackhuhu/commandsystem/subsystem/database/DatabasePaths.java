package org.blackhuhu.commandsystem.subsystem.database;

import com.google.common.hash.Hashing;
import net.neoforged.fml.loading.FMLPaths;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/** 数据库和文件网共用游戏实例的配置目录。存档路径只用于区分缓存，不作为写入位置。 */
public final class DatabasePaths {
    private DatabasePaths() {}

    public static Path root() {
        // 独立 Java 检查没有启动 FML，沿用加载器定义的相对配置路径。
        Path config = Objects.requireNonNullElse(FMLPaths.CONFIGDIR.get(), FMLPaths.CONFIGDIR.relative());
        return config.resolve("command_system").toAbsolutePath().normalize();
    }

    public static Path cache() {
        return root().resolve("cache");
    }

    public static Path localCache() {
        return cache().resolve("local");
    }

    public static Path serverCache() {
        return cache().resolve("server");
    }

    public static Path clientCache() {
        return cache().resolve("client");
    }

    public static String worldId(Path world) {
        String path = world.toAbsolutePath().normalize().toString();
        return "world-" + Hashing.sha256().hashUnencodedChars(path);
    }

    static void initialize() {
        Path directory = cache();
        try {
            Files.createDirectories(directory);
        } catch (IOException failure) {
            throw new IllegalStateException("无法创建数据库缓存目录 " + directory, failure);
        }
    }
}

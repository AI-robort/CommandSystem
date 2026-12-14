package org.blackhuhu.commandsystem.subsystem.database;

import com.google.common.hash.Hashing;
import net.neoforged.fml.loading.FMLPaths;
import org.blackhuhu.commandsystem.api.database.RegistrationPath;
import org.blackhuhu.commandsystem.api.sub_system.command_system.CommandSystem;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.subsystem.database.cache.CacheImpl;
import org.blackhuhu.commandsystem.subsystem.database.file_source.RootFiles;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/** 数据库和文件网共用游戏实例的配置目录。存档路径只用于区分缓存，不作为写入位置。 */
public final class DatabasePaths {
    private DatabasePaths() {}

    public static Path root() {
        // 独立 Java 检查没有启动 FML，沿用加载器定义的相对配置路径。
        Path config = Objects.requireNonNullElse(FMLPaths.CONFIGDIR.get(), FMLPaths.CONFIGDIR.relative());
        return config.resolve(CommandSystem.KEY).toAbsolutePath().normalize();
    }

    public static Path cache() {
        return configDirectory(CacheImpl.Directories.INSTANCE);
    }

    public static Path localCache() {
        return configDirectory(CacheImpl.Directories.INSTANCE.local);
    }

    public static Path serverCache() {
        return configDirectory(CacheImpl.Directories.INSTANCE.server);
    }

    public static Path clientCache() {
        return configDirectory(CacheImpl.Directories.INSTANCE.client);
    }

    private static Path configDirectory(RegistrationPath directory) {
        return root().resolve(relative(directory, CommandSystem.KEY));
    }

    public static String worldId(Path world) {
        String path = world.toAbsolutePath().normalize().toString();
        return "world-" + Hashing.sha256().hashUnencodedChars(path);
    }

    /** 注册时先验证完整逻辑目录。文件模板使用同一份相对前缀，不能借重写切换来源。 */
    public static String relative(RegistrationPath node, String source) {
        String directory = node.directory();
        String prefix = source + ":";
        if (!directory.startsWith(prefix)) throw new IllegalArgumentException("注册目录来源不匹配 " + directory);
        String path = directory.substring(prefix.length());
        if (path.isEmpty()) return path;
        if (!path.endsWith("/")) throw new IllegalArgumentException("目录须以 / 结束 " + directory);
        for (String part : path.substring(0, path.length() - 1).split("/", -1)) {
            if (!RootFiles.validFolder(part)) throw new IllegalArgumentException("非法注册目录 " + directory);
        }
        return path;
    }

    /** 先校验整批声明，再由父到子去重创建。动态包根仅参与逻辑寻址。 */
    public static synchronized void initialize(Collection<RegistrationPath> declarations) {
        var pending = new ArrayDeque<>(declarations);
        pending.add(CacheImpl.Directories.INSTANCE);
        Path root = root();
        Set<Path> directories = new LinkedHashSet<>();
        var expanded = new HashSet<RegistrationPath>();
        directories.add(root);
        while (!pending.isEmpty()) {
            var node = pending.removeFirst();
            if (!expanded.add(node)) continue;
            String source = node.directory().startsWith(ControlPack.KEY + ":") ? ControlPack.KEY : CommandSystem.KEY;
            String relative = relative(node, source);
            if (source.equals(CommandSystem.KEY) && !relative.isEmpty()) {
                Path directory = root;
                for (String segment : relative.split("/")) {
                    directory = directory.resolve(segment);
                    directories.add(directory);
                }
            }
            pending.addAll(node.directories());
        }
        try {
            Files.createDirectories(root.getParent());
            requireDirectory(root.getParent());
            for (Path path : directories) {
                if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(path);
                requireDirectory(path);
            }
        } catch (IOException failure) {
            throw new IllegalStateException("无法初始化指令系统目录 " + root + "，" + failure.getMessage(), failure);
        }
    }

    /** 扫包和安装页面前重新校验固定目录，拒绝文件、目录链接和重解析点。 */
    public static void requireDirectory(Path path) throws IOException {
        var attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        var actual = path.toRealPath();
        if (!attrs.isDirectory() || attrs.isOther() || attrs.isSymbolicLink()
                || !path.toAbsolutePath().normalize().equals(actual)
                || !path.getFileName().toString().equals(actual.getFileName().toString())) {
            throw new IOException("需要普通目录 " + path);
        }
    }
}

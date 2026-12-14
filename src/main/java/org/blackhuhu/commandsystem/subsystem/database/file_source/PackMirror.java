package org.blackhuhu.commandsystem.subsystem.database.file_source;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ControlPackCatalog;
import org.blackhuhu.commandsystem.subsystem.database.DatabasePaths;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** 展示副本从不参与寻址。只替换本模组上次生成的普通文件，保留未知文件及整个 custom 目录。 */
final class PackMirror {
    private PackMirror() {}

    static synchronized void refresh(Path config, ResourceManager resources,
                                     Map<ResourceLocation, byte[]> manifests) throws IOException {
        DatabasePaths.requireDirectory(config);
        Path root = config.resolve(ControlPackCatalog.BUILTIN_ROOT);
        DatabasePaths.requireDirectory(root);
        Path ledger = root.resolve(".commandsystem-files");
        Set<String> old = new HashSet<>();
        if (Files.exists(ledger, LinkOption.NOFOLLOW_LINKS)) {
            var bytes = PackIndex.localBytes(ledger, 1024 * 1024);
            old.addAll(new String(bytes, java.nio.charset.StandardCharsets.UTF_8).lines().toList());
        }
        var next = new TreeSet<String>();
        for (var manifest : manifests.entrySet()) {
            var id = manifest.getKey();
            String base = id.getPath().substring(0, id.getPath().lastIndexOf('/') + 1);
            String folder = id.getNamespace() + "/" + base.substring(ControlPackCatalog.RESOURCE_ROOT.length() + 1);
            if (!write(root, folder + "pack.json", manifest.getValue(), old, next)) continue;
            var files = resources.listResources(base + "client", file -> file.getNamespace().equals(id.getNamespace())
                    && file.getPath().startsWith(base + "client/"));
            for (var file : files.entrySet()) {
                String path = file.getKey().getPath().substring(base.length());
                try (var in = file.getValue().open()) {
                    write(root, folder + path, PackIndex.limited(in, 4 * 1024 * 1024), old, next);
                }
            }
        }
        for (String removed : old) {
            if (next.contains(removed)) continue;
            Path file = target(root, removed, false);
            if (file == null || !Files.exists(file, LinkOption.NOFOLLOW_LINKS)) continue;
            if (FileSources.localAttributes(file).isRegularFile() && file.equals(file.toRealPath())) Files.delete(file);
        }
        replace(ledger, String.join("\n", next).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static Path target(Path root, String name, boolean create) throws IOException {
        String[] parts = name.split("/", -1);
        if (parts.length < 3 || !(parts.length == 3 && parts[2].equals("pack.json")
                || parts.length > 3 && parts[2].equals("client"))) throw new IOException("展示副本路径错误");
        Path dir = root;
        for (int i = 0; i < parts.length; i++) {
            if (!FileSources.validName(parts[i])) throw new IOException("非法副本路径");
            dir = dir.resolve(parts[i]);
            if (i < parts.length - 1) {
                if (Files.notExists(dir, LinkOption.NOFOLLOW_LINKS)) {
                    if (!create) return null;
                    Files.createDirectory(dir);
                }
                DatabasePaths.requireDirectory(dir);
            }
        }
        return dir;
    }

    private static boolean write(Path root, String name, byte[] bytes, Set<String> old, Set<String> next)
            throws IOException {
        Path file = target(root, name, true);
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS) && (!old.contains(name)
                || !FileSources.localAttributes(file).isRegularFile() || !file.equals(file.toRealPath()))) {
            com.mojang.logging.LogUtils.getLogger().warn("跳过未托管的展示文件 {}", file);
            return false;
        }
        replace(file, bytes);
        next.add(name);
        return true;
    }

    private static void replace(Path file, byte[] data) throws IOException {
        Path tmp = Files.createTempFile(file.getParent(), ".pack-", ".tmp");
        try {
            Files.write(tmp, data);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(tmp); }
    }
}

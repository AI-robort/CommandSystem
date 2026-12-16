package org.blackhuhu.commandsystem.subsystem.database.file_source;

import com.mojang.logging.LogUtils;
import net.minecraft.server.packs.resources.ResourceManager;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ControlPackCatalog;
import org.blackhuhu.commandsystem.subsystem.database.DatabasePaths;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

import static java.nio.charset.StandardCharsets.UTF_8;

/** 展示副本从不参与寻址。只替换本模组上次生成的普通文件，保留未知文件及整个 custom 目录。 */
final class PackMirror {
    private static final Logger LOG = LogUtils.getLogger();

    private PackMirror() {}

    static synchronized int refresh(Path config, ResourceManager resources,
                                    List<PackIndex.Bundled> manifests, PackIndex index) throws IOException {
        DatabasePaths.requireDirectory(config);
        Path root = config.resolve(ControlPackCatalog.BUILTIN_ROOT);
        DatabasePaths.requireDirectory(root);
        Path ledger = root.resolve(".commandsystem-files");
        Set<String> old = new HashSet<>();
        if (Files.exists(ledger, LinkOption.NOFOLLOW_LINKS)) {
            var bytes = PackIndex.localBytes(ledger, 1024 * 1024);
            old.addAll(new String(bytes, UTF_8).lines().toList());
        }
        var next = new TreeSet<String>();
        int refreshed = 0;
        for (var manifest : manifests) {
            var pack = manifest.pack();
            String folder = pack.namespace() + "/" + pack.prefix().substring(ControlPackCatalog.RESOURCE_ROOT.length() + 1);
            try {
                if (index.unified()) {
                    var layout = index.layout(pack.key());
                    if (layout == null) continue;
                    var graph = layout.graph();
                    write(root, folder + Build.FILE_NAME, layout.publicConfig(manifest.bytes()), old, next);
                    for (String file : graph.files().keySet()) {
                        write(root, folder + file, index.read(pack.key(), "client", file), old, next);
                    }
                    refreshed++;
                    continue;
                }
                write(root, folder + ControlPackCatalog.MANIFEST, manifest.bytes(), old, next);
                String client = pack.prefix() + ControlPack.CLIENT_ROOT;
                var files = resources.listResources(client, id -> id.getNamespace().equals(pack.namespace())
                        && id.getPath().startsWith(client + "/"));
                for (var file : files.entrySet()) {
                    String relative = file.getKey().getPath().substring(client.length() + 1);
                    PackIndex.validate(relative);
                    try (var in = file.getValue().open()) {
                        write(root, folder + ControlPack.CLIENT_ROOT + "/" + relative,
                                PackIndex.limited(in, 4 * 1024 * 1024), old, next);
                    }
                }
                refreshed++;
            } catch (IOException | RuntimeException failure) {
                // 单个包写入失败时保留该包旧记录，其他包仍可刷新，下次启动可重试。
                if (!index.unified()) old.stream().filter(path -> path.startsWith(folder)).forEach(next::add);
                LOG.warn("无法完整刷新展示副本 {}，使用数据包原件", pack.key(), failure);
            }
        }
        for (String removed : old) {
            if (next.contains(removed)) continue;
            try {
                Path file = target(root, removed, false);
                if (file != null && Files.exists(file, LinkOption.NOFOLLOW_LINKS)
                        && FileSources.localAttributes(file).isRegularFile() && file.equals(file.toRealPath())) {
                    Files.delete(file);
                }
            } catch (IOException | RuntimeException failure) {
                LOG.warn("无法清理过期的展示文件 {}", removed, failure);
            }
        }
        replace(ledger, String.join("\n", next).getBytes(UTF_8));
        return refreshed;
    }

    private static Path target(Path root, String name, boolean create) throws IOException {
        String[] parts = name.split("/", -1);
        if (parts.length < 3) throw new IOException("展示副本路径错误");
        String relative = String.join("/", Arrays.copyOfRange(parts, 2, parts.length));
        if (!relative.equals(Build.FILE_NAME) && !relative.equals(ControlPackCatalog.MANIFEST))
            PackIndex.validateEntry(relative);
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

    private static void write(Path root, String name, byte[] bytes, Set<String> old, Set<String> next)
            throws IOException {
        Path file = target(root, name, true);
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS) && (!old.contains(name)
                || !FileSources.localAttributes(file).isRegularFile() || !file.equals(file.toRealPath()))) {
            throw new IOException("保留未托管或非普通的展示文件 " + file);
        }
        replace(file, bytes);
        next.add(name);
    }

    private static void replace(Path file, byte[] data) throws IOException {
        Path tmp = Files.createTempFile(file.getParent(), ".pack-", ".tmp");
        try {
            Files.write(tmp, data);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(tmp); }
    }
}

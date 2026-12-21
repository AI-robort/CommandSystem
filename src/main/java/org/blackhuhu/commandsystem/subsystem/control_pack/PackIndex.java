package org.blackhuhu.commandsystem.subsystem.control_pack;

import net.minecraft.server.packs.resources.ResourceManager;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.subsystem.control_pack.PackSource;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.database.bridge.ChangeSignal;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.subsystem.file_save.FileRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.file_save.RootFiles;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.version.VersionManager;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/** 每个逻辑端一份。一次扫描同时为本端的账号选版，只读取清单，业务文件由句柄按需读取。 */
public final class PackIndex {
    private static final System.Logger LOG = System.getLogger(PackIndex.class.getName());
    private static final String BUILD = "build.json";
    private final RootFiles root;
    private final FileRegistryImpl registry;
    private final ChangeSignal changes = new ChangeSignal();
    private volatile Scan current = new Scan();

    private PackIndex(RootFiles root, FileRegistryImpl registry) {
        this.root = root;
        this.registry = registry;
    }

    static PackIndex of(DataTable table) {
        var registry = FileRegistryImpl.of(table);
        return registry.index(PackIndex.class, files -> new PackIndex(files, registry));
    }

    /** 保留原手动重载入口。文件注册表统一发布资源，控制包和其他索引按需订阅。 */
    public static void reload(DataTable table, ResourceManager resources) {
        FileRegistryImpl.of(table).reload(resources);
    }

    Side side() { return root.side(); }

    void initialize() { current.entries(); }

    PackBuild get(String key, DirtyMarkTransfer dirty) {
        return get(key, null, dirty);
    }

    PackBuild get(String key, Side partition, DirtyMarkTransfer dirty) {
        if (dirty != null) changes.watch(dirty);
        var scan = current;
        var found = scan.entries().get(key);
        if (found == null) return null;
        var selected = found.declaration();
        // 单人游戏的另一端可能已先写入只含自己分区的清单。只补整段缺失的分区，
        // 不用原包覆盖用户改过的键，也不在角色不同的同名文件之间混读。
        if (partition != null && selected.build().get(partition.directory()).isEmpty())
            return scan.originals.getOrDefault(selected, selected);
        return selected;
    }

    private final class Scan {
        final DirtyMarkTransfer manifests = new DirtyMarkTransfer(this::changed);
        private final Map<String, VersionManager.Entry<PackBuild>> selected = new LinkedHashMap<>();
        private final Map<PackBuild, PackBuild> originals = new IdentityHashMap<>();
        private boolean scanned;

        private void changed() {
            synchronized (PackIndex.this) {
                if (current != this) return;
                current = new Scan();
            }
            changes.changed();
        }

        synchronized Map<String, VersionManager.Entry<PackBuild>> entries() {
            if (scanned) return selected;
            var resources = registry.resources(manifests);
            selected.clear();
            originals.clear();
            var versions = new VersionManager<>(side().directory() + "/control_pack", selected);
            scanCustom(versions);
            resources.manifests(ControlPack.KEY).forEach((id, data) ->
                    consider(versions, new ResourcePackSource(root, resources.manager(), id), data));
            scanned = true;
            return selected;
        }

        private void scanCustom(VersionManager<String, PackBuild> versions) {
            var custom = root.root().resolve("custom");
            if (!Files.isDirectory(custom)) return;
            try {
                if (!root.checkedPath(new File("custom")).equals(root.root().toRealPath().resolve("custom")))
                    throw new IllegalArgumentException("custom 不能越过目录链接");
                try (var folders = Files.list(custom)) {
                    folders.filter(Files::isDirectory).sorted().forEach(folder ->
                            consider(versions, new LocalPackSource(root, folder.getFileName().toString()), null));
                }
            } catch (IOException | IllegalArgumentException | SecurityException error) {
                LOG.log(System.Logger.Level.WARNING, "无法扫描控制包目录 " + custom, error);
            }
        }

        private void consider(VersionManager<String, PackBuild> versions, PackSource source, DataObject manifest) {
            String address = source.address(BUILD);
            try {
                var data = manifest == null ? source.read(BUILD, manifests) : manifest;
                if (IssuedHandle.failed(data)) {
                    if ("FILE_NOT_FOUND".equals(PackBuild.text(data, "errorCode"))) return;
                    throw new IOException("清单读取失败 " + PackBuild.text(data, "errorCode"));
                }
                var build = PackBuild.parse(source, data);
                if (source instanceof ResourcePackSource resource) {
                    String directory = PackDefaults.folder(resource.build());
                    var local = selected.get(build.key());
                    if (local != null && local.declaration().source() instanceof LocalPackSource file
                            && file.directory().equals(directory)
                            && versions.compare(local.implementationVersion(), build.version()) == 0) {
                        originals.put(local.declaration(), build);
                        return;
                    }
                }
                String provider = source instanceof LocalPackSource ? "custom" : "resource";
                versions.register(build.key(), new VersionManager.Entry<>(build.version(), provider, address, build));
            } catch (IOException | RuntimeException error) {
                LOG.log(System.Logger.Level.WARNING, "跳过控制包 " + address + "，" + error.getMessage());
            }
        }
    }
}

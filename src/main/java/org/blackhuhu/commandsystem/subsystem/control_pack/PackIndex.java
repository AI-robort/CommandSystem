package org.blackhuhu.commandsystem.subsystem.control_pack;

import net.minecraft.server.packs.resources.ResourceManager;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.subsystem.control_pack.PackSource;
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
import java.util.LinkedHashMap;
import java.util.Map;

/** 每个逻辑端一份。一次扫描同时为本端的账号选版，只读取清单，业务文件由句柄按需读取。 */
public final class PackIndex {
    private static final System.Logger LOG = System.getLogger(PackIndex.class.getName());
    private static final String BUILD = "build.json";
    private final RootFiles root;
    private final ChangeSignal changes = new ChangeSignal();
    private volatile Scan current = new Scan(ResourceManager.Empty.INSTANCE);

    private PackIndex(RootFiles root) {
        this.root = root;
    }

    static PackIndex of(DataTable table) {
        return FileRegistryImpl.of(table).index(PackIndex.class, PackIndex::new);
    }

    /** 资源就绪或重载时切换来源。首次需要时才在工作线程扫描。 */
    public static void reload(DataTable table, ResourceManager resources) {
        var index = of(table);
        index.replace(null, resources);
    }

    private void replace(Scan expected, ResourceManager resources) {
        synchronized (this) {
            if (expected != null && current != expected) return;
            current = new Scan(resources);
        }
        changes.changed();
    }

    Side side() { return root.side(); }

    void initialize() { current.entries(); }

    PackBuild get(String key, DirtyMarkTransfer dirty) {
        if (dirty != null) changes.watch(dirty);
        var found = current.entries().get(key);
        return found == null ? null : found.declaration();
    }

    private final class Scan {
        final ResourceManager resources;
        final DirtyMarkTransfer manifests = new DirtyMarkTransfer(this::changed);
        private Map<String, VersionManager.Entry<PackBuild>> selected;

        Scan(ResourceManager resources) { this.resources = resources; }

        private void changed() { replace(this, resources); }

        synchronized Map<String, VersionManager.Entry<PackBuild>> entries() {
            if (selected != null) return selected;
            var entries = new LinkedHashMap<String, VersionManager.Entry<PackBuild>>();
            var versions = new VersionManager<>(side().directory() + "/control_pack", entries);
            scanCustom(versions);
            resources.listResources("control_pack", id -> id.getPath().endsWith("/" + BUILD))
                    .keySet().stream().sorted().forEach(id ->
                            consider(versions, new ResourcePackSource(root, resources, id)));
            return selected = Map.copyOf(entries);
        }

        private void scanCustom(VersionManager<String, PackBuild> versions) {
            var custom = root.root().resolve("custom");
            if (!Files.isDirectory(custom)) return;
            try {
                if (!root.checkedPath(new File("custom")).equals(root.root().toRealPath().resolve("custom")))
                    throw new IllegalArgumentException("custom 不能越过目录链接");
                try (var folders = Files.list(custom)) {
                    folders.filter(Files::isDirectory).sorted().forEach(folder ->
                            consider(versions, new LocalPackSource(root, folder.getFileName().toString())));
                }
            } catch (IOException | IllegalArgumentException | SecurityException error) {
                LOG.log(System.Logger.Level.WARNING, "无法扫描控制包目录 " + custom, error);
            }
        }

        private void consider(VersionManager<String, PackBuild> versions, PackSource source) {
            String address = source.address(BUILD);
            try {
                var data = source.read(BUILD, manifests);
                if (IssuedHandle.failed(data)) {
                    if ("FILE_NOT_FOUND".equals(PackBuild.text(data, "errorCode"))) return;
                    throw new IOException("清单读取失败 " + PackBuild.text(data, "errorCode"));
                }
                var build = PackBuild.parse(source, data);
                String provider = source instanceof LocalPackSource ? "custom" : "resource";
                versions.register(build.key(), new VersionManager.Entry<>(build.version(), provider, address, build));
            } catch (IOException | RuntimeException error) {
                LOG.log(System.Logger.Level.WARNING, "跳过控制包 " + address + "，" + error.getMessage());
            }
        }
    }
}

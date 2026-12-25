package org.blackhuhu.commandsystem.subsystem.control_pack;

import com.google.common.hash.HashCode;
import com.google.common.hash.Hashing;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.subsystem.control_pack.PackSource;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.subsystem.file_save.defaults.BuildFiles;
import org.blackhuhu.commandsystem.subsystem.file_save.defaults.BuildResources;
import org.blackhuhu.commandsystem.util.file_reader_write.ResourceFileReader;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.WeakHashMap;

/** 仅在游戏资源重载时核对仍被使用的文件。标记归调用方持有，包不保留账号或文件正文。 */
final class ResourcePackSource implements PackSource {
    private record Content(String path, HashCode hash) {}
    private final Map<DirtyMarkTransfer, Content> active = new WeakHashMap<>();
    private volatile BuildResources resources;
    private final DataFileReader files;
    private final ResourceLocation folder;
    private final String copyFolder;

    ResourcePackSource(BuildResources resources, DataFileReader files, ResourceLocation manifest) {
        this.resources = resources;
        this.files = files;
        copyFolder = PackDefaults.folder(manifest);
        String path = manifest.getPath();
        folder = manifest.withPath(path.substring(0, path.lastIndexOf('/') + 1));
    }

    @Override public String address(String path) { return "resource:" + folder + path; }

    String copyFolder() { return copyFolder; }

    @Override public DataObject read(String path, DirtyMarkTransfer dirty) throws IOException {
        var current = resources;
        var target = locate(current, path);
        if (target.isEmpty()) {
            if (dirty != null) watchMissing(path, dirty);
            return IssuedHandle.error("FILE_NOT_FOUND");
        }
        var bytes = ResourceFileReader.bytes(target.get());
        if (dirty != null) {
            var content = new Content(path, Hashing.sha256().hashBytes(bytes));
            synchronized (this) {
                if (resources != current) return IssuedHandle.error("REAPPLY");
                active.put(dirty, content);
            }
        }
        return ResourceFileReader.parse(files, bytes, path);
    }

    /** 未发布的本地图也要在下一次资源重载补齐缺失项时通知原调用者。 */
    synchronized void watchMissing(String path, DirtyMarkTransfer mark) {
        if (locate(resources, path).isPresent()) mark.markDirty();
        else active.put(mark, new Content(path, null));
    }

    /** 同一路径只核对一次。交给索引在发布完新快照、释放锁之后再通知。 */
    synchronized void reload(BuildResources next, List<Runnable> notifications) {
        if (resources == next) return;
        var checked = new HashMap<String, Optional<HashCode>>();
        active.entrySet().removeIf(entry -> {
            var content = entry.getValue();
            var fresh = checked.computeIfAbsent(content.path(), path -> {
                try {
                    var target = locate(next, path);
                    if (target.isPresent()) return Optional.of(Hashing.sha256().hashBytes(ResourceFileReader.bytes(target.get())));
                } catch (IOException | RuntimeException failure) {
                    // 资源删除、损坏或落到新的嵌套包内，旧读取均应失效。
                }
                return Optional.empty();
            });
            if (Objects.equals(content.hash(), fresh.orElse(null))) return false;
            notifications.add(entry.getKey()::markDirty);
            return true;
        });
        resources = next;
    }

    private Optional<Resource> locate(BuildResources source, String path) {
        if (!BuildFiles.relativeFile(path)) throw new IllegalArgumentException("无效包内资源路径");
        var id = ResourceLocation.tryBuild(folder.getNamespace(), folder.getPath() + path);
        if (id == null) throw new IllegalArgumentException("无效包内资源路径");
        for (int slash = path.indexOf('/'); slash >= 0; slash = path.indexOf('/', slash + 1)) {
            var nested = folder.withPath(folder.getPath() + path.substring(0, slash + 1) + "build.json");
            if (source.getResource(nested).isPresent()) throw new IllegalArgumentException("路径进入了另一个控制包");
        }
        return source.getResource(id);
    }
}

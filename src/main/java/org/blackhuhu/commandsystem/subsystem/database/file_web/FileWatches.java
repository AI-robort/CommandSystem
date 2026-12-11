package org.blackhuhu.commandsystem.subsystem.database.file_web;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static java.nio.file.StandardWatchEventKinds.*;

/** 每个目录只登记一次。由本端 tick 非阻塞地取走事件，不为账号或文件创建轮询线程。 */
final class FileWatches {
    private final Map<Path, WatchKey> directories = new HashMap<>();
    private final Map<Path, Path> registrations = new HashMap<>();
    private WatchService service;

    // 文件或目录被删除时，先监听最近的现存目录，创建事件到达后再逐层恢复。
    private static Path directory(Path file) {
        Path parent = file.getParent();
        while (parent != null && !Files.isDirectory(parent)) parent = parent.getParent();
        return parent;
    }

    void watch(Path file) throws IOException {
        Path parent = directory(file);
        if (parent == null) throw new IOException("找不到可监听的文件目录 " + file);
        WatchKey key = directories.get(parent);
        if (key == null || !key.isValid()) {
            if (service == null) service = file.getFileSystem().newWatchService();
            directories.put(parent, parent.register(service, ENTRY_CREATE, ENTRY_MODIFY, ENTRY_DELETE));
        }
        registrations.put(file, parent);
    }

    Set<Path> poll() {
        if (service == null) return Set.of();
        WatchKey key = service.poll();
        if (key == null) return Set.of();
        var changed = new HashSet<Path>();
        do {
            Path dir = (Path) key.watchable();
            for (var event : key.pollEvents()) {
                changed.add(event.kind() == OVERFLOW ? dir : dir.resolve((Path) event.context()));
            }
            if (!key.reset() && directories.remove(dir, key)) changed.add(dir);
        } while ((key = service.poll()) != null);
        return changed;
    }

    void retain(Set<Path> paths) {
        if (service == null) return;
        // 只按实际登记的目录清理。新目录刚创建、事件尚未处理时，不能撤掉对其父目录的监听。
        registrations.keySet().retainAll(paths);
        var keep = new HashSet<>(registrations.values());
        directories.entrySet().removeIf(entry -> {
            if (keep.contains(entry.getKey())) return false;
            entry.getValue().cancel();
            return true;
        });
        if (directories.isEmpty()) {
            try {
                service.close();
            } catch (IOException failure) {
                System.getLogger(FileWatches.class.getName()).log(System.Logger.Level.WARNING, "关闭文件监听失败", failure);
            } finally {
                service = null;
            }
        }
    }
}

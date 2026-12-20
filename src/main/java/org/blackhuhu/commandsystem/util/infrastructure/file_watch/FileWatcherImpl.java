package org.blackhuhu.commandsystem.util.infrastructure.file_watch;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.file_watch.FileWatcher;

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

/** 每个实例独立消费事件，同一实例中的文件共用目录监听。由持有方串行调用。 */
public final class FileWatcherImpl implements FileWatcher {
    private static final System.Logger LOGGER = System.getLogger(FileWatcherImpl.class.getName());

    private static final class Changes {
        final Set<Path> names = new HashSet<>();
        final Set<Path> replaced = new HashSet<>();
        boolean all;
    }

    private final Map<Path, WatchKey> directories = new HashMap<>();
    // 文件对应的是实际登记的目录。父目录缺失时，该目录可能是更高一级的祖先。
    private final Map<Path, Path> registrations = new HashMap<>();
    private final Set<Path> pending = new HashSet<>();
    private final Set<Path> replacements = new HashSet<>();
    private final Set<Path> reconnect = new HashSet<>();
    private WatchService service;
    private boolean closed;

    private void checkOpen() {
        if (closed) throw new IllegalStateException("文件监听器已关闭");
    }

    private static Path normalize(Path path) {
        return path.toAbsolutePath().normalize();
    }

    @Override
    public void watch(Path file) throws IOException {
        checkOpen();
        Path path = normalize(file);
        if (registrations.containsKey(path)) return;
        // 先把已排队的事件分给原有监听，避免新加入或重新登记的文件拿到旧通知。
        collect();
        try {
            attach(path);
        } catch (IOException | RuntimeException failure) {
            prune();
            throw failure;
        }
    }

    private void attach(Path file) throws IOException {
        Path dir = file.getParent();
        while (dir != null && !Files.isDirectory(dir)) dir = dir.getParent();
        if (dir == null) throw new IOException("找不到可监听的文件目录 " + file);
        if (service == null) service = dir.getFileSystem().newWatchService();
        // 目录改名时系统监听键可能仍跟随旧目录。额外在上一级观察该目录名的移入、移出。
        if (dir.getParent() != null) {
            try {
                register(dir.getParent());
            } catch (IOException | SecurityException unavailable) {
                // 上一级可能无权列举，仍允许直接监听已获准访问的目录。
            }
        }
        register(dir);
        registrations.put(file, dir);
        // 查找祖先到完成登记之间，缺失的下一级可能已经出现，下一次 poll 要补上这次变化。
        if (!dir.equals(file.getParent()) && Files.isDirectory(dir.resolve(file.getName(dir.getNameCount())))) {
            reconnect.add(file);
        }
    }

    private void register(Path dir) throws IOException {
        WatchKey key = directories.get(dir);
        if (key == null || !key.isValid()) {
            directories.put(dir, dir.register(service, ENTRY_CREATE, ENTRY_MODIFY, ENTRY_DELETE));
        }
    }

    private void collect() {
        if (service == null) return;
        WatchKey key = service.poll();
        if (key == null) return;
        var changes = new HashMap<WatchKey, Changes>();
        // 取完当前队列再复位。持续写入的目录每轮只处理一次，避免一直占用调用线程。
        do {
            var batch = new Changes();
            changes.put(key, batch);
            for (var event : key.pollEvents()) {
                if (event.kind() == OVERFLOW) batch.all = true;
                else {
                    Path name = (Path) event.context();
                    batch.names.add(name);
                    if (event.kind() != ENTRY_MODIFY) batch.replaced.add(name);
                }
            }
        } while ((key = service.poll()) != null);
        changes.forEach((source, batch) -> {
            if (!source.reset()) batch.all = true;
        });

        var displaced = new HashSet<Path>();
        directories.forEach((dir, source) -> {
            Changes parent = changes.get(directories.get(dir.getParent()));
            if (!source.isValid() || parent != null && (parent.all || parent.replaced.contains(dir.getFileName()))) {
                displaced.add(dir);
            }
        });

        registrations.forEach((file, dir) -> {
            if (displaced.contains(dir)) {
                pending.add(file);
                replacements.add(file);
                reconnect.add(file);
                return;
            }
            Changes batch = changes.get(directories.get(dir));
            if (batch == null) return;
            // 只比较被监听目录下的第一级名称。子目录变化会影响登记在其下的所有目标。
            if (!batch.all && !batch.names.contains(file.getName(dir.getNameCount()))) return;
            pending.add(file);
            if (batch.all || batch.replaced.contains(file.getName(dir.getNameCount()))) replacements.add(file);
            if (!dir.equals(file.getParent())) reconnect.add(file);
        });
        if (!displaced.isEmpty()) {
            var keep = new HashSet<>(directories.keySet());
            keep.removeAll(displaced);
            keepDirectories(keep);
        }
    }

    @Override
    public Set<Path> poll() {
        return poll(null);
    }

    /** 与变化集合一起取出曾被创建、删除或整体替换的路径。普通写入只修改文件版本。 */
    public Set<Path> poll(Set<Path> replaced) {
        checkOpen();
        collect();
        if (!reconnect.isEmpty()) {
            var retry = Set.copyOf(reconnect);
            reconnect.clear();
            for (Path file : retry) {
                try {
                    attach(file);
                    pending.add(file);
                } catch (IOException | SecurityException failure) {
                    // 目录可能在重新登记时又被移动。下一轮继续尝试，恢复后补报一次。
                    reconnect.add(file);
                }
            }
            prune();
        }
        if (pending.isEmpty()) return Set.of();
        Set<Path> snapshot = Set.copyOf(pending);
        if (replaced != null) replaced.addAll(replacements);
        replacements.clear();
        pending.clear();
        return snapshot;
    }

    @Override
    public void unwatch(Path file) {
        checkOpen();
        if (registrations.remove(normalize(file)) != null) prune();
    }

    @Override
    public void retain(Set<Path> files) {
        checkOpen();
        var keep = new HashSet<Path>();
        for (Path file : files) keep.add(normalize(file));
        if (registrations.keySet().retainAll(keep)) prune();
    }

    private void prune() {
        pending.retainAll(registrations.keySet());
        replacements.retainAll(registrations.keySet());
        reconnect.retainAll(registrations.keySet());
        if (registrations.isEmpty()) {
            directories.clear();
            if (service != null) {
                try {
                    service.close();
                } catch (IOException failure) {
                    LOGGER.log(System.Logger.Level.WARNING, "关闭文件监听失败", failure);
                }
                service = null;
            }
            return;
        }
        var keep = new HashSet<Path>();
        for (Path dir : registrations.values()) {
            keep.add(dir);
            if (dir.getParent() != null) keep.add(dir.getParent());
        }
        keepDirectories(keep);
    }

    private void keepDirectories(Set<Path> keep) {
        // 多条目录路径可能对应同一个系统监听键，只有最后一个使用者退出时才取消。
        var unused = new HashSet<>(directories.values());
        directories.keySet().retainAll(keep);
        directories.values().forEach(unused::remove);
        unused.forEach(WatchKey::cancel);
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        registrations.clear();
        prune();
    }
}

package org.blackhuhu.commandsystem.subsystem.backend.build_config;

import com.mojang.logging.LogUtils;
import org.blackhuhu.commandsystem.subsystem.database.file_source.PackIndex;
import org.blackhuhu.commandsystem.util.infrastructure.file_watch.FileWatcherImpl;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;

/** 每个服务端索引监听一次已知自定义包。后台校验新入口，只有最新一轮能在服务端线程发布。 */
public final class PackBuildWatcher implements AutoCloseable {
    private final FileWatcherImpl files = new FileWatcherImpl();
    private final Map<Path,String> paths;
    private final PackIndex index;
    private final Set<String> changed = new HashSet<>();
    private final Map<String, CompletableFuture<Runnable>> pending = new HashMap<>();

    public PackBuildWatcher(PackIndex index) {
        this.index = index;
        paths = index.configFiles();
        paths.forEach((path,key) -> {
            try { files.watch(path); }
            catch (IOException unavailable) { LogUtils.getLogger().warn("无法监听控制包 {}", key, unavailable); }
        });
    }

    public void tick(Runnable rescan) {
        for (var path : files.poll()) {
            String key = paths.get(path);
            if (key != null) changed.add(key);
        }
        pending.entrySet().removeIf(entry -> {
            if (!entry.getValue().isDone()) return false;
            if (!changed.contains(entry.getKey())) {
                try { entry.getValue().join().run(); }
                catch (RuntimeException invalid) {
                    LogUtils.getLogger().warn("保留控制包 {} 上次有效的入口", entry.getKey(), invalid);
                }
            }
            return true;
        });
        changed.removeIf(key -> {
            if (pending.containsKey(key)) return false;
            pending.put(key, CompletableFuture.supplyAsync(() -> {
                try { return index.prepareUpdate(key, rescan); }
                catch (IOException error) { throw new CompletionException(error); }
            }, task -> Thread.ofVirtual().name("pack-config").start(task)));
            return true;
        });
    }

    @Override public void close() {
        files.close();
        pending.values().forEach(task -> task.cancel(false));
        pending.clear();
    }
}

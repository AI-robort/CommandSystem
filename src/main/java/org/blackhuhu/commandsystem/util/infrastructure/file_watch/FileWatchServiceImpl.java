package org.blackhuhu.commandsystem.util.infrastructure.file_watch;

import com.google.common.hash.HashCode;
import com.google.common.hash.Hashing;
import com.google.common.io.MoreFiles;
import net.neoforged.fml.util.thread.SidedThreadGroup;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.file_watch.FileWatchService;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.file_watch.FileWatcher;

import java.io.IOException;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 每端共用一个监听器。登记和消费系统事件串行进行，置脏在锁外执行。 */
public final class FileWatchServiceImpl implements FileWatchService {
    private static final System.Logger LOGGER = System.getLogger(FileWatchServiceImpl.class.getName());

    private static final class Registration extends WeakReference<DirtyMarkTransfer> {
        final Path file;

        Registration(Path file, DirtyMarkTransfer mark, ReferenceQueue<DirtyMarkTransfer> queue) {
            super(mark, queue);
            this.file = file;
        }
    }

    private static final class WatchedFile {
        final Set<Registration> marks = new HashSet<>();
        HashCode content;
    }

    private final FileWatcher watcher;
    private final Map<Path, WatchedFile> watched = new HashMap<>();
    private final Map<Path, WatchedFile> pending = new HashMap<>();
    private final ReferenceQueue<DirtyMarkTransfer> released = new ReferenceQueue<>();
    private final Thread worker;
    private boolean started;
    private volatile boolean closed;

    public FileWatchServiceImpl(SidedThreadGroup group) {
        this(group, new FileWatcherImpl());
    }

    FileWatchServiceImpl(SidedThreadGroup group, FileWatcher watcher) {
        this.watcher = watcher;
        worker = group.newThread(this::run);
        worker.setName("CommandSystem-FileWatcher-" + group.getSide());
        worker.setDaemon(true);
    }

    @Override
    public synchronized void start() {
        if (closed) throw new IllegalStateException("文件监听服务已关闭");
        if (started) return;
        worker.start();
        started = true;
    }

    @Override
    public synchronized void watch(Path file, DirtyMarkTransfer dirtyMark) throws IOException {
        if (!started || closed) throw new IllegalStateException("文件监听服务未运行");
        Objects.requireNonNull(dirtyMark, "脏标记");
        Path path = file.toAbsolutePath().normalize();
        WatchedFile entry = watched.get(path);
        if (entry == null) {
            entry = new WatchedFile();
            watcher.watch(path);
            try {
                entry.content = content(path);
            } catch (IOException | RuntimeException failure) {
                watcher.unwatch(path);
                throw failure;
            }
            watched.put(path, entry);
            notifyAll();
        }
        for (var registration : entry.marks) {
            if (registration.refersTo(dirtyMark)) return;
        }
        entry.marks.add(new Registration(path, dirtyMark, released));
    }

    @Override
    public synchronized void unwatch(Path file) {
        Path path = file.toAbsolutePath().normalize();
        WatchedFile entry = watched.remove(path);
        if (entry == null) return;
        pending.remove(path);
        // 已经取出、尚未置脏的通知也随这次登记失效。
        entry.marks.forEach(Registration::clear);
        watcher.unwatch(path);
    }

    /** 只在首次登记和收到文件事件时计算摘要。缺失和空文件是两种状态。 */
    private static HashCode content(Path file) throws IOException {
        try {
            return MoreFiles.asByteSource(file).hash(Hashing.sha256());
        } catch (NoSuchFileException missing) {
            return null;
        }
    }

    private void run() {
        while (!closed) {
            try {
                synchronized (this) {
                    while (!closed && watched.isEmpty()) wait();
                }
                if (closed) return;
                Thread.sleep(100);
                poll();
            } catch (InterruptedException interrupted) {
                if (closed) return;
            } catch (RuntimeException failure) {
                LOGGER.log(System.Logger.Level.WARNING, "处理文件变化失败", failure);
            }
        }
    }

    private void poll() {
        Map<Path, WatchedFile> batch;
        synchronized (this) {
            if (closed) return;
            // 不依赖文件事件，也不需要每轮遍历所有仍存活的标记。
            boolean removed = false;
            while (released.poll() instanceof Registration registration) {
                Path file = registration.file;
                WatchedFile entry = watched.get(file);
                if (entry != null && entry.marks.remove(registration) && entry.marks.isEmpty()) {
                    watched.remove(file);
                    pending.remove(file);
                    removed = true;
                }
            }
            if (removed) watcher.retain(watched.keySet());
            for (Path file : watcher.poll()) {
                WatchedFile entry = watched.get(file);
                if (entry != null) pending.put(file, entry);
            }
            if (pending.isEmpty()) return;
            batch = Map.copyOf(pending);
        }
        var dirty = new ArrayList<Registration>();
        for (var change : batch.entrySet()) {
            if (closed) return;
            Path file = change.getKey();
            WatchedFile entry = change.getValue();
            HashCode latest;
            try {
                latest = content(file);
            } catch (IOException | SecurityException busy) {
                // 写入方可能仍占用文件。保留本次事件，下一轮再确认。
                continue;
            }
            synchronized (this) {
                // 计算摘要期间可能已取消并重新登记同一路径，旧结果只能交给原来的登记。
                if (!pending.remove(file, entry)) continue;
                if (Objects.equals(entry.content, latest)) continue;
                entry.content = latest;
                dirty.addAll(entry.marks);
            }
        }
        var notified = new HashSet<DirtyMarkTransfer>();
        for (var registration : dirty) {
            DirtyMarkTransfer mark;
            synchronized (this) {
                if (closed) return;
                mark = registration.get();
            }
            if (mark != null && notified.add(mark)) mark.markDirty();
        }
    }

    @Override
    public void close() {
        synchronized (this) {
            if (!closed) {
                closed = true;
                worker.interrupt();
                watched.clear();
                pending.clear();
                watcher.close();
            }
        }
        // 置脏回调也可以触发关闭。等待线程退出时不能持有它还会使用的锁。
        if (Thread.currentThread() == worker) return;
        try {
            worker.join();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}

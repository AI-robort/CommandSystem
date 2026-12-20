package org.blackhuhu.commandsystem.util.infrastructure.file_watch;

import net.neoforged.fml.util.thread.SidedThreadGroups;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.file_watch.FileWatcher;

import java.io.IOException;
import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** 使用真实文件系统，按登记文件检查通知，不依赖底层事件的合并次数。 */
public final class FileWatcherCheck {
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("command-system-watch-").toAbsolutePath().normalize();
        try {
            independent(Files.createDirectory(root.resolve("shared")));
            retain(Files.createDirectory(root.resolve("retain")));
            recovery(Files.createDirectory(root.resolve("recovery")));
            movedDirectory(Files.createDirectory(root.resolve("rename")));
            replacement(Files.createDirectory(root.resolve("replacement")));
            serviceLifecycle(root);
            unwatchDuringDispatch(Files.createDirectory(root.resolve("cancel")));
        } finally {
            try (var files = Files.walk(root)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
            }
        }
        System.out.println("FileWatcherCheck OK");
    }

    /** 始终不报告文件事件，确保清理只依赖脏标记的生命周期。 */
    private static final class IdleWatcher implements FileWatcher {
        final Set<Path> files = ConcurrentHashMap.newKeySet();
        volatile Thread worker;

        @Override public void watch(Path file) { check(files.add(file), "同一文件重复登记底层监听"); }
        @Override public Set<Path> poll() { worker = Thread.currentThread(); return Set.of(); }
        @Override public void unwatch(Path file) { files.remove(file); }
        @Override public void retain(Set<Path> keep) { files.retainAll(keep); }
        @Override public void close() { files.clear(); }
    }

    private static void serviceLifecycle(Path dir) throws Exception {
        var backend = new IdleWatcher();
        var service = new FileWatchServiceImpl(SidedThreadGroups.SERVER, backend);
        Path shared = dir.resolve("shared.dat");
        Path other = dir.resolve("other.dat");
        var keep = new DirtyMarkTransfer();
        expect(IllegalStateException.class, () -> service.watch(shared, keep));
        try (service) {
            service.start();
            service.start();
            service.watch(shared, keep);
            service.watch(dir.resolve("./shared.dat"), keep);
            var temporary = new DirtyMarkTransfer();
            service.watch(shared, temporary);
            service.watch(other, temporary);
            check(backend.files.size() == 2, "同一标记应能关联多个文件");
            var released = new WeakReference<>(temporary);
            temporary = null;
            long start = System.nanoTime();
            while (backend.files.contains(other)) {
                check(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(10), "空闲文件未自动解除监听");
                if (!released.refersTo(null)) System.gc();
                Thread.sleep(50);
            }
            check(released.refersTo(null), "服务强持有了标记");
            check(backend.files.equals(Set.of(shared)) && !keep.isDirty(), "清理影响了同一文件的存活标记");

            var second = new DirtyMarkTransfer();
            service.watch(shared, second);
            service.watch(other, second);
            keep.markDirty();
            service.unwatch(dir.resolve("unused/../shared.dat"));
            service.unwatch(shared);
            check(backend.files.equals(Set.of(other)), "按路径取消应立即解除该文件的全部监听");
            check(keep.isDirty() && !second.isDirty(), "取消监听不能修改标记的脏状态");
            service.unwatch(other);
            check(backend.files.isEmpty(), "剩余路径未释放");
            Reference.reachabilityFence(second);
        }
        service.close();
        check(backend.files.isEmpty() && !backend.worker.isAlive(), "关闭后仍占用监听资源");
        expect(IllegalStateException.class, service::start);
        expect(IllegalStateException.class, () -> service.watch(shared, keep));
    }

    private static void unwatchDuringDispatch(Path dir) throws Exception {
        Path file = Files.writeString(dir.resolve("value.txt"), "before");
        try (var service = new FileWatchServiceImpl(SidedThreadGroups.CLIENT)) {
            service.start();
            var cancelled = new CountDownLatch(1);
            Runnable cancel = () -> {
                service.unwatch(file);
                cancelled.countDown();
            };
            var first = new DirtyMarkTransfer(cancel);
            var second = new DirtyMarkTransfer(cancel);
            service.watch(file, first);
            service.watch(file, second);
            Files.writeString(file, "changed");
            check(cancelled.await(5, TimeUnit.SECONDS), "首次置脏未触发取消");

            var updated = new CountDownLatch(1);
            var next = new DirtyMarkTransfer(updated::countDown);
            service.watch(file, next);
            Files.writeString(file, "new");
            check(updated.await(5, TimeUnit.SECONDS), "重新登记后未收到新变化");
            check(first.isDirty() != second.isDirty(), "取消后仍向同一路径的其他旧标记分发");
            Reference.reachabilityFence(next);
        }
    }

    private static void independent(Path dir) throws Exception {
        Path shared = dir.resolve("shared.txt");
        Path cwd = Path.of("").toAbsolutePath();
        Path base = dir.getRoot().equals(cwd.getRoot()) ? cwd.relativize(dir) : dir;
        Path alias = base.resolve("unused/../shared.txt");
        Path sibling = dir.resolve("sibling.txt");
        Path ignored = dir.resolve("ignored.txt");
        try (FileWatcher first = new FileWatcherImpl(); FileWatcher second = new FileWatcherImpl()) {
            first.watch(alias);
            first.watch(sibling);
            second.watch(shared);
            check(first.poll().isEmpty() && second.poll().isEmpty(), "登记本身不产生变化");
            Files.createFile(ignored);
            Files.createFile(shared);
            await(second, shared);
            first.watch(shared);
            first.watch(alias);
            var snapshot = await(first, shared);
            expect(UnsupportedOperationException.class, () -> snapshot.remove(shared));

            Files.writeString(shared, "changed");
            await(second, shared);
            first.unwatch(alias);
            first.unwatch(ignored);
            Files.createFile(sibling);
            await(first, sibling);
            check(snapshot.equals(Set.of(shared)), "后续取走事件不能改变已返回的快照");

            first.watch(ignored);
            first.unwatch(sibling);
            Files.delete(shared);
            await(second, shared);
            Files.delete(ignored);
            await(first, ignored);
            closeAndCheck(first, shared);
            Files.createFile(shared);
            await(second, shared);
        }
    }

    private static void closeAndCheck(FileWatcher watcher, Path file) throws IOException {
        watcher.close();
        watcher.close();
        expect(IllegalStateException.class, watcher::poll);
        expect(IllegalStateException.class, () -> watcher.watch(file));
        expect(IllegalStateException.class, () -> watcher.unwatch(file));
        expect(IllegalStateException.class, () -> watcher.retain(Set.of()));
    }

    private static void retain(Path dir) throws Exception {
        Path keep = dir.resolve("keep.txt");
        Path drop = dir.resolve("drop.txt");
        Path extra = dir.resolve("extra.txt");
        try (FileWatcher watcher = new FileWatcherImpl()) {
            watcher.watch(keep);
            watcher.watch(drop);
            try {
                watcher.watch(dir.getRoot());
                throw new AssertionError("文件系统根没有可监听的父目录");
            } catch (IOException expected) {
                // 失败不能撤销先前登记的 keep 和 drop。
            }
            Files.createFile(drop);
            watcher.retain(Set.of(dir.resolve("./keep.txt"), extra));
            Files.createFile(extra);
            Files.writeString(drop, "ignored");
            Files.createFile(keep);
            await(watcher, keep);

            watcher.retain(Set.of());
            watcher.watch(drop);
            Files.writeString(keep, "ignored");
            Files.delete(drop);
            await(watcher, drop);
        }
    }

    private static void recovery(Path dir) throws Exception {
        Path outer = dir.resolve("outer");
        Path inner = outer.resolve("inner");
        Path file = inner.resolve("resource.txt");
        try (FileWatcher watcher = new FileWatcherImpl()) {
            watcher.watch(file);
            Files.createDirectory(outer);
            await(watcher, file);
            Files.createDirectory(inner);
            await(watcher, file);

            // 此时目录还是空的，通知只能来自目录本身的失效。
            Files.delete(inner);
            await(watcher, file);
            Files.delete(outer);
            await(watcher, file);
            Files.createDirectories(inner);
            await(watcher, file);
            Files.createFile(file);
            await(watcher, file);
            Files.writeString(file, "restored");
            await(watcher, file);
            Files.delete(file);
            await(watcher, file);
        }
    }

    private static void movedDirectory(Path dir) throws Exception {
        Path folder = Files.createDirectory(dir.resolve("live"));
        Path file = folder.resolve("data.txt");
        Path moved = dir.resolve("backup");
        try (FileWatcher watcher = new FileWatcherImpl()) {
            watcher.watch(file);
            Files.move(folder, moved);
            await(watcher, file);
            Files.createDirectory(folder);
            await(watcher, file);
            Files.writeString(file, "new");
            await(watcher, file);
        }
    }

    private static void replacement(Path dir) throws Exception {
        Path file = Files.writeString(dir.resolve("data.txt"), "before");
        Path staged = Files.writeString(dir.resolve("data.tmp"), "after");
        try (FileWatcher watcher = new FileWatcherImpl()) {
            watcher.watch(file);
            Files.move(staged, file, StandardCopyOption.REPLACE_EXISTING);
            await(watcher, file);
        }
    }

    /** 只等待正向信号，同目录里先前写入的其他文件不能混入当前通知。 */
    private static Set<Path> await(FileWatcher watcher, Path expected) throws InterruptedException {
        long start = System.nanoTime();
        do {
            Set<Path> changed = watcher.poll();
            if (!changed.isEmpty()) {
                check(changed.equals(Set.of(expected)), "期望 " + expected + "，实际 " + changed);
                return changed;
            }
            TimeUnit.MILLISECONDS.sleep(10);
        } while (System.nanoTime() - start < TimeUnit.SECONDS.toNanos(10));
        throw new AssertionError("未收到文件变化 " + expected);
    }

    @FunctionalInterface
    private interface Action {
        void run() throws IOException;
    }

    private static void expect(Class<? extends RuntimeException> type, Action action) throws IOException {
        try {
            action.run();
        } catch (RuntimeException failure) {
            if (type.isInstance(failure)) return;
            throw failure;
        }
        throw new AssertionError("预期抛出 " + type.getSimpleName());
    }

    private static void check(boolean passed, String message) {
        if (!passed) throw new AssertionError(message);
    }
}

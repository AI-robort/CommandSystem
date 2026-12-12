package org.blackhuhu.commandsystem.util.infrastructure.file_watch;

import org.blackhuhu.commandsystem.api.util.file_watch.FileWatcher;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.Set;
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
        } finally {
            try (var files = Files.walk(root)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
            }
        }
        System.out.println("FileWatcherCheck OK");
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

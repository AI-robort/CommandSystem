package org.blackhuhu.commandsystem.subsystem.file_save;

import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.file_watch.FileWatchService;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.util.Side;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/** 本端根目录。直接请求和模块提供的文件都经过相同的边界检查，再交给后缀读写器。 */
public record RootFiles(Side side, Path root, DataFileReader files, FileWatchService watcher) {
    public RootFiles {
        root = root.toAbsolutePath().normalize();
    }

    public static boolean relativeFile(String path) {
        return !path.contains(":") && !path.contains("\\") && relative(path);
    }

    static boolean relative(String path) {
        if (path.isBlank() || path.indexOf('\0') >= 0 || (path.length() >= 2 && path.charAt(1) == ':')) return false;
        for (String part : path.split("/", -1)) {
            if (part.isBlank() || part.equals(".") || part.equals("..") || !part.equals(part.strip())) return false;
        }
        return true;
    }

    CompletionStage<DataObject> read(String request, DirtyMarkTransfer dirty) {
        return read(() -> Optional.of(new File(request)), dirty);
    }

    CompletionStage<DataObject> read(Supplier<Optional<File>> resolve, DirtyMarkTransfer dirty) {
        return CompletableFuture.supplyAsync(() -> {
            var file = resolve.get();
            if (file.isEmpty()) return IssuedHandle.error("FILE_NOT_FOUND");
            Path target;
            try {
                target = checkedPath(file.get());
            } catch (IllegalArgumentException | SecurityException rejected) {
                return IssuedHandle.error("INVALID_PATH");
            } catch (IOException failure) {
                return IssuedHandle.error("READ_FAILED");
            }
            if (watcher != null) {
                try {
                    watcher.watch(target, dirty);
                } catch (IOException | RuntimeException failure) {
                    return IssuedHandle.error("WATCH_FAILED");
                }
            }
            return files.reader(target);
        });
    }

    public Path checkedPath(File file) throws IOException {
        String path = file.getPath().replace('\\', '/');
        if (file.isAbsolute() || !relativeFile(path)) throw new IllegalArgumentException(path);
        Path target = root.resolve(path).normalize();
        if (!target.startsWith(root)) throw new IllegalArgumentException(path);

        // 缺失文件也可以监听。先检查已存在的每一层，尤其是指向根外的目录链接。
        if (Files.notExists(root, LinkOption.NOFOLLOW_LINKS)) return target;
        Path base = root.toRealPath();
        Path current = base;
        for (Path part : root.relativize(target)) {
            current = current.resolve(part);
            if (Files.notExists(current, LinkOption.NOFOLLOW_LINKS)) continue;
            current = current.toRealPath();
            if (!current.startsWith(base)) throw new IllegalArgumentException(path);
        }
        return current;
    }
}

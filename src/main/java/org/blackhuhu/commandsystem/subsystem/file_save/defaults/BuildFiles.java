package org.blackhuhu.commandsystem.subsystem.file_save.defaults;

import org.blackhuhu.commandsystem.subsystem.file_save.RootFiles;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;

/** 一份清单的文件边界。写入比读取更严格，逐层拒绝链接和 Windows 目录联接。 */
final class BuildFiles {
    private static final Object PUBLISH = new Object();
    private final Path root;
    private final Path directory;

    BuildFiles(Path root, String folder) {
        this.root = root;
        directory = folder.isEmpty() ? root : resolve(root, folder);
    }

    private static Path resolve(Path parent, String name) {
        if (!RootFiles.relativeFile(name))
            throw new IllegalArgumentException("无效的相对路径 " + name);
        for (String part : name.split("/")) {
            if (part.endsWith(".")) throw new IllegalArgumentException("无效的文件名 " + part);
        }
        return parent.resolve(name);
    }

    private Path target(String name) {
        Path target = resolve(directory, name);
        if (directory.equals(root) && root.relativize(target).getName(0).toString().equalsIgnoreCase("custom"))
            throw new IllegalArgumentException("根清单不能写入控制包目录 " + name);
        return target;
    }

    private static BasicFileAttributes attributes(Path path) throws IOException {
        try {
            var attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (attrs.isSymbolicLink() || attrs.isOther()) throw new IOException("拒绝链接或特殊文件 " + path);
            return attrs;
        } catch (NoSuchFileException missing) {
            return null;
        }
    }

    private static boolean directory(Path path, boolean create) throws IOException {
        var attrs = attributes(path);
        if (attrs == null && create) {
            try {
                Files.createDirectory(path);
            } catch (FileAlreadyExistsException concurrent) {
                // 单人游戏的另一端可能正在补同一个目录，仍须验证它的类型。
            }
            attrs = attributes(path);
        }
        if (attrs == null) return false;
        if (!attrs.isDirectory()) throw new IOException("目录被文件占用 " + path);
        return true;
    }

    private boolean parents(Path path, boolean create) throws IOException {
        if (create && Files.notExists(root.getParent())) Files.createDirectories(root.getParent());
        if (!directory(root, create)) return false;
        if (!root.equals(path)) {
            Path current = root;
            for (Path part : root.relativize(path)) {
                current = current.resolve(part);
                if (!directory(current, create)) return false;
            }
        }
        return true;
    }

    boolean exists() throws IOException {
        return parents(directory, false);
    }

    Path directory() { return directory; }

    void mkdir(String name) throws IOException {
        parents(target(name), true);
    }

    Path existing(String name) throws IOException {
        Path file = target(name);
        if (!parents(file.getParent(), false)) return null;
        var attrs = attributes(file);
        if (attrs == null) return null;
        if (!attrs.isRegularFile()) throw new IOException("目标不是普通文件 " + file);
        return file;
    }

    @FunctionalInterface
    interface Source {
        InputStream open() throws IOException;
    }

    /** 先检查目标，再开资源。只发布完整的临时文件，永远不使用 REPLACE_EXISTING。 */
    void copy(String name, Source source) throws IOException {
        if (existing(name) != null) return;
        Path file = target(name);
        Path parent = file.getParent();
        try (var input = source.open()) {
            parents(parent, true);
            Path temp = Files.createTempFile(parent, ".build-", ".tmp");
            try {
                try (var output = Files.newOutputStream(temp)) {
                    input.transferTo(output);
                }
                synchronized (PUBLISH) {
                    if (existing(name) == null) Files.move(temp, file);
                }
            } finally {
                Files.deleteIfExists(temp);
            }
        }
    }
}

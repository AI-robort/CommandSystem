package org.blackhuhu.commandsystem.subsystem.file_save.defaults;

import org.blackhuhu.commandsystem.database.file.build;
import org.blackhuhu.commandsystem.util.Side;
import org.jetbrains.annotations.ApiStatus;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;

/** 一份清单的文件边界。默认写入和公共文件读取都逐层拒绝链接和 Windows 目录联接。 */
@ApiStatus.Internal
public final class BuildFiles {
    private static final Object PUBLISH = new Object();
    private final Path root;
    private final Path directory;

    BuildFiles(Path root, String folder) {
        this.root = root;
        directory = folder.isEmpty() ? root : resolve(root, folder);
        if (!folder.isEmpty() && reserved(first(directory)))
            throw new IllegalArgumentException("默认文件不能访问根清单或烘焙目录 " + folder);
    }

    public static boolean relativeFile(String name) {
        if (name == null || name.isBlank() || name.indexOf(':') >= 0 || name.indexOf('\\') >= 0 || name.indexOf('\0') >= 0)
            return false;
        for (String part : name.split("/", -1)) {
            if (part.isBlank() || part.endsWith(".") || !part.equals(part.strip())) return false;
        }
        return true;
    }

    /** 注册和写入共用相对 cache 的边界，仅允许共享文件名或本端一级目录。 */
    public static boolean bakeProduct(String name, Side side) {
        if (!relativeFile(name) || name.indexOf('*') >= 0 || name.indexOf('?') >= 0) return false;
        int slash = name.indexOf('/');
        if (slash < 0) return !name.equalsIgnoreCase("client") && !name.equalsIgnoreCase("server");
        return slash == name.lastIndexOf('/') && name.substring(0, slash).equals(side.directory());
    }

    private static Path resolve(Path parent, String name) {
        if (!relativeFile(name)) throw new IllegalArgumentException("无效的相对路径 " + name);
        return parent.resolve(name);
    }

    private String first(Path target) {
        return root.relativize(target).getName(0).toString();
    }

    private static boolean reserved(String name) {
        return name.equalsIgnoreCase("build.json") || name.equalsIgnoreCase(build.BAKE.directory());
    }

    /** 签发时只查相对路径，不访问磁盘。 */
    public static boolean publicFile(String name) {
        if (!relativeFile(name)) return false;
        int slash = name.indexOf('/');
        String first = slash == -1 ? name : name.substring(0, slash);
        return !reserved(first) && !first.equalsIgnoreCase(build.CONTROL_PACK.directory())
                && !first.equalsIgnoreCase(build.BUILTIN.directory());
    }

    /** 缺失时也返回可监听的路径，已存在的各层均要通过与写入相同的检查。 */
    public static Path checkedFile(Path root, String name) throws IOException {
        var files = new BuildFiles(root, "");
        var target = files.existing(name);
        return target == null ? files.target(name) : target;
    }

    /** 仅控制包来源使用。包目录只能是 custom 下的直属目录，不能沿链接或经过另一个包根。 */
    public static Path checkedPackFile(Path root, String folder, String name) throws IOException {
        if (!relativeFile(folder) || folder.contains("/")) throw new IllegalArgumentException("无效控制包目录");
        var pack = new BuildFiles(root, build.CONTROL_PACK.directory() + "/" + folder);
        var target = pack.target(name);
        pack.existing(name);
        for (var dir = target.getParent(); !dir.equals(pack.directory); dir = dir.getParent()) {
            if (attributes(dir.resolve("build.json")) != null)
                throw new IllegalArgumentException("路径进入了另一个控制包 " + name);
        }
        return target;
    }

    private Path target(String name) {
        if (directory.equals(root) && !publicFile(name))
            throw new IllegalArgumentException("根清单不能写入保留路径 " + name);
        return resolve(directory, name);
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
        if (!directory(root.getParent(), create) || !directory(root, create)) return false;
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

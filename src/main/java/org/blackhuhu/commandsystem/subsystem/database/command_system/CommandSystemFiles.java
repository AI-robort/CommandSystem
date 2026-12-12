package org.blackhuhu.commandsystem.subsystem.database.command_system;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceProvider;

import java.io.BufferedInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Collections;
import java.util.List;
import java.util.NavigableSet;
import java.util.TreeSet;
import java.util.zip.ZipFile;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.READ;

/**
 * 本端宿主共用的物理读取。源文件视图只绑定配置根，不访问数据库或查询烘焙成品。
 * 持有者负责运行时的开关。单次读取关闭流，跨多次读取的 ZIP 和私有通道由持有者关闭。
 */
public final class CommandSystemFiles {
    public static final int SOURCE_LIMIT = 4 << 20;
    private final Path root;

    public CommandSystemFiles(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    /** 解析最近的现存祖先，保证已删除的文件仍能按原路径查询节点。 */
    public static Path identity(Path path) {
        Path existing = path;
        while (existing != null && !Files.exists(existing, NOFOLLOW_LINKS)) existing = existing.getParent();
        if (existing == null) throw new IllegalArgumentException("文件系统根不存在 " + path);
        try {
            return existing.toRealPath().resolve(existing.relativize(path));
        } catch (IOException failure) {
            throw new IllegalArgumentException("无法解析文件真实路径 " + path, failure);
        }
    }

    private boolean visible(Path path) {
        return path.startsWith(root) && path.equals(path.normalize())
                && (path.equals(root) || !path.getName(root.getNameCount()).toString().equalsIgnoreCase("cache"));
    }

    private void check(Path path) {
        if (!visible(path)) throw new SecurityException("文件越出可读范围 " + path);
    }

    /** 文件网接受根内的别名，别名和实际目标都不得指向私有存储。 */
    public Path resolve(String name) {
        Path path = root.resolve(name).normalize();
        check(path);
        Path actual = identity(path);
        check(actual);
        if (!scope(path).equals(scope(actual))) throw new SecurityException("文件别名越出所属包根 " + name);
        return actual;
    }

    private Path scope(Path path) {
        Path local = root.relativize(path);
        if (local.getNameCount() < 2) return root;
        String group = local.getName(0).toString();
        return group.equalsIgnoreCase("builtin") || group.equalsIgnoreCase("custom")
                ? root.resolve(local.subpath(0, 2)) : root;
    }

    private BasicFileAttributes attributes(Path path) throws IOException {
        check(path);
        var attrs = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (!path.equals(path.toRealPath())) throw new SecurityException("文件身份发生变化 " + path);
        return attrs;
    }

    public boolean directory(Path path) throws IOException {
        return visible(path) && Files.isDirectory(path, NOFOLLOW_LINKS) && path.equals(path.toRealPath());
    }

    public boolean regular(Path path) throws IOException {
        return visible(path) && Files.isRegularFile(path, NOFOLLOW_LINKS) && path.equals(path.toRealPath());
    }

    public Object directoryKey(Path path) throws IOException {
        var attrs = attributes(path);
        if (!attrs.isDirectory()) throw new FileNotFoundException(path.toString());
        return attrs.fileKey();
    }

    public List<Path> children(Path directory) throws IOException {
        if (!directory(directory)) return List.of();
        try (var entries = Files.list(directory)) {
            return entries.filter(this::visible).sorted().toList();
        } catch (UncheckedIOException failure) {
            throw failure.getCause();
        }
    }

    /** 缓存扫描和控制包枚举均跳过链接与配置根下的 cache 整棵子树。 */
    public NavigableSet<String> files(Path base, String prefix) throws IOException {
        var names = new TreeSet<String>();
        Path start = base.resolve(prefix);
        if (!start.startsWith(base) || !directory(start)) return names;
        Files.walkFileTree(start, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path path, BasicFileAttributes attrs) throws IOException {
                return visible(path) && path.equals(path.toRealPath())
                        ? FileVisitResult.CONTINUE : FileVisitResult.SKIP_SUBTREE;
            }

            @Override public FileVisitResult visitFile(Path path, BasicFileAttributes attrs) throws IOException {
                if (attrs.isRegularFile() && visible(path) && path.equals(path.toRealPath())) {
                    String name = base.relativize(path).toString().replace(path.getFileSystem().getSeparator(), "/");
                    if (relative(name)) names.add(name);
                }
                return FileVisitResult.CONTINUE;
            }
        });
        return names;
    }

    /** 包内文件和缓存任务输入采用规范相对名。文件网 import 的相对解析在上层完成。 */
    public static boolean relative(String name) {
        if (name == null || name.isBlank() || name.indexOf('\\') >= 0 || name.indexOf(':') >= 0
                || name.indexOf('\0') >= 0) return false;
        for (String part : name.split("/", -1)) {
            if (part.isBlank() || part.equals(".") || part.equals("..")) return false;
        }
        return true;
    }

    public byte[] read(Path path, int limit) throws IOException {
        if (!attributes(path).isRegularFile()) throw new FileNotFoundException(path.toString());
        return limited(Files.newInputStream(path, NOFOLLOW_LINKS), path.toString(), limit);
    }

    public static byte[] read(ResourceProvider provider, ResourceLocation id) throws IOException {
        if (provider == null) throw new IOException("本端资源管理器尚未就绪");
        return limited(provider.open(id), id.toString(), SOURCE_LIMIT);
    }

    private static byte[] limited(InputStream stream, String name, int limit) throws IOException {
        try (stream) {
            byte[] bytes = stream.readNBytes(limit + 1);
            if (bytes.length > limit) throw new IOException("文件超过 " + limit + " 字节 " + name);
            return bytes;
        }
    }

    public Archive archive(Path file) throws IOException {
        if (!attributes(file).isRegularFile()) throw new FileNotFoundException(file.toString());
        return new Archive(new ZipFile(file.toFile()));
    }

    /** 一批读取使用同一个中央目录。限制每个条目解压后的实际大小，不限制整个 ZIP 为 4 MiB。 */
    public static final class Archive implements AutoCloseable {
        private final ZipFile zip;
        private NavigableSet<String> names;

        private Archive(ZipFile zip) { this.zip = zip; }

        public NavigableSet<String> names() throws IOException {
            if (names != null) return names;
            var result = new TreeSet<String>();
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                if (entry.isDirectory() || !relative(entry.getName())) continue;
                if (!result.add(entry.getName())) throw new IOException("ZIP 包含重名文件 " + entry.getName());
            }
            return names = Collections.unmodifiableNavigableSet(result);
        }

        /** 优先根清单，否则按规范名称选择第一份仅嵌套一层的清单。 */
        public String prefix(String marker) throws IOException {
            if (names().contains(marker)) return "";
            return names.stream().filter(name -> name.endsWith("/" + marker) && name.indexOf('/') == name.lastIndexOf('/'))
                    .map(name -> name.substring(0, name.indexOf('/') + 1)).findFirst().orElse(null);
        }

        public byte[] read(String name) throws IOException {
            var entry = zip.getEntry(name);
            if (entry == null || entry.isDirectory()) throw new FileNotFoundException(name);
            return limited(zip.getInputStream(entry), name, SOURCE_LIMIT);
        }

        @Override public void close() throws IOException { zip.close(); }
    }

    /** 仅供磁盘存储在原路径锁内读取。流式校验和索引读取都在同一文件句柄上进行。 */
    public static SeekableByteChannel openCache(Path store, Path path) throws IOException {
        if (!path.startsWith(store) || !path.equals(path.normalize())) throw new IOException("缓存文件越界 " + path);
        try {
            Path parent = path.getParent();
            if (!Files.readAttributes(parent, BasicFileAttributes.class, NOFOLLOW_LINKS).isDirectory()
                    || !parent.equals(parent.toRealPath())) throw new IOException("缓存目录不安全 " + parent);
            if (!Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS).isRegularFile()) return null;
            return Files.newByteChannel(path, READ, NOFOLLOW_LINKS);
        } catch (NoSuchFileException missing) {
            return null;
        }
    }

    /** 客户端宿主传入自己的固定存档位置，只有文件不存在才作首次启动处理。 */
    public static InputStream openSave(Path file) throws IOException {
        if (Files.notExists(file, NOFOLLOW_LINKS)) return null;
        if (!file.equals(file.toRealPath()) || !Files.isRegularFile(file, NOFOLLOW_LINKS)) {
            throw new IOException("存档位置无效 " + file);
        }
        return new BufferedInputStream(Files.newInputStream(file, NOFOLLOW_LINKS));
    }
}

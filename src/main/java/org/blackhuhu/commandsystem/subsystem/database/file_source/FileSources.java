package org.blackhuhu.commandsystem.subsystem.database.file_source;

import com.google.common.hash.Hashing;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceProvider;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.util.infrastructure.ProducerStamp;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayDeque;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

/** 文件来源内部的磁盘、ZIP 和本端资源路径处理。只在指定的资源根内读取。 */
final class FileSources {
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final Pattern ZIP_PATH = Pattern.compile("\\.zip/", Pattern.CASE_INSENSITIVE);
    private final Path root;
    private final Supplier<ResourceProvider> resources;
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    FileSources(Path root, Supplier<ResourceProvider> resources) {
        this.root = real(root.toAbsolutePath().normalize());
        this.resources = Objects.requireNonNull(resources);
    }

    /** 同一来源的别名共用一个入口。这里只保存文件身份和判新信息，正文及成品归数据库缓存管理。 */
    Entry source(String fullKey) {
        int split = fullKey.indexOf(':');
        if (split <= 0 || fullKey.substring(0, split).isBlank()) throw new IllegalArgumentException("缺少文件来源键");
        String canonical = normalize(fullKey.substring(split + 1));
        Path file = watchedFile(canonical);
        String name = canonical;
        if (file != null) {
            name = root.relativize(file).toString().replace('\\', '/');
            if (name.isEmpty()) throw new IllegalArgumentException("缺少文件名");
            if (canonical.startsWith("zip:")) name = "zip:" + name + canonical.substring(canonical.indexOf("!/"));
        }
        String key = fullKey.substring(0, split + 1) + name;
        return entries.computeIfAbsent(key, ignored -> new Entry(key, canonical, file));
    }

    private record Metadata(FileTime modified, long size, Object fileKey, FileTime created) {}

    private static final class Identity implements FileSource.Identity {}

    private record Revision(long value) implements Stamp {
        @Override public boolean same(Stamp other) { return other != null && value == other.value(); }
    }

    private record Frame(FileSource.Identity identity, Stamp stamp, byte[] bytes, String fingerprint)
            implements FileSource.Snapshot {
        @Override public byte[] bytes() { return bytes.clone(); }
    }

    /** 由 Cache 在后台调用。ZIP 按外层归档判新，每个条目按自己的内容核对本地成品。 */
    final class Entry implements Cache.PersistentSource<FileSource.Snapshot> {
        private final String key;
        private final String canonical;
        private final Path file;
        private final ProducerStamp clock = new ProducerStamp();
        private Identity identity = new Identity();
        private Metadata metadata;
        private Revision revision;
        private String fingerprint;

        private Entry(String key, String canonical, Path file) {
            this.key = key;
            this.canonical = canonical;
            this.file = file;
        }

        @Override public String key() { return key; }

        /** 文件监听或资源重载通知先使原戳失效，即使时间与大小完全没变。 */
        synchronized void invalidate() {
            revision = null;
            fingerprint = null;
        }

        @Override public synchronized Stamp stamp() throws IOException {
            if (file != null) {
                Metadata next;
                try {
                    next = metadata(file);
                } catch (IOException | SecurityException failure) {
                    invalidate();
                    metadata = null;
                    identity = new Identity();
                    throw failure;
                }
                if (!next.equals(metadata)) {
                    if (metadata != null && (!Objects.equals(next.fileKey(), metadata.fileKey())
                            || !next.created().equals(metadata.created()))) identity = new Identity();
                    metadata = next;
                    invalidate();
                }
            }
            if (revision == null) {
                clock.now();
                revision = new Revision(clock.value());
            }
            return revision;
        }

        @Override public String fingerprint(Stamp expected) throws IOException {
            synchronized (this) {
                verify(expected);
                if (fingerprint != null) return fingerprint;
            }
            return snapshot(expected).fingerprint();
        }

        @Override public CompletionStage<FileSource.Snapshot> load(Stamp expected) {
            try {
                return CompletableFuture.completedFuture(snapshot(expected));
            } catch (IOException | RuntimeException failure) {
                return CompletableFuture.failedFuture(failure);
            }
        }

        private Frame snapshot(Stamp expected) throws IOException {
            verify(expected);
            byte[] bytes = read(canonical);
            String digest = Hashing.sha256().hashBytes(bytes).toString();
            synchronized (this) {
                verify(expected);
                if (fingerprint != null && !fingerprint.equals(digest)) {
                    invalidate();
                    throw new IOException("校验指纹后文件已变化 " + key);
                }
                fingerprint = digest;
                return new Frame(identity, revision, bytes, digest);
            }
        }

        private void verify(Stamp expected) throws IOException {
            if (!stamp().same(expected)) throw new IOException("文件版本已变化 " + key);
        }
    }

    String normalize(String path) {
        String name = checked(path);
        if (name.startsWith("zip:")) {
            int split = name.indexOf("!/");
            if (split <= 4) throw new IllegalArgumentException("ZIP 路径应为 zip:归档路径!/文件路径");
            return archive(disk(checked(name.substring(4, split))), name.substring(split + 2));
        }
        if (isResource(name)) {
            int colon = name.indexOf(':');
            String namespace = name.substring(0, colon).toLowerCase(Locale.ROOT);
            String inner = inner(name.substring(colon + 1)).toLowerCase(Locale.ROOT);
            var location = ResourceLocation.tryBuild(namespace, inner);
            if (location == null || namespace.isEmpty() || namespace.equals(".") || namespace.equals("..")) {
                throw new IllegalArgumentException("资源标识无效 " + path);
            }
            return location.toString();
        }
        // 先定位归档边界，再归一化内部路径，不能让 zip/../foo 退回磁盘。
        var zip = ZIP_PATH.matcher(name);
        while (zip.find()) {
            Path file = disk(name.substring(0, zip.end() - 1));
            if (!Files.isDirectory(file)) return archive(file, name.substring(zip.end()));
        }
        return disk(name).toString();
    }

    /** 已规范化的父文件决定来源及包根，import 只能给出相对文件名。 */
    String resolve(String parent, String child) {
        String relative = checked(child);
        if (relative.startsWith("/") || relative.contains(":")) {
            throw new IllegalArgumentException("import 必须使用相对路径 " + child);
        }
        if (parent.startsWith("zip:") || isResource(parent)) {
            boolean zip = parent.startsWith("zip:");
            int start = zip ? parent.indexOf("!/") + 2 : parent.indexOf(':') + 1;
            int folder = Math.max(start, parent.lastIndexOf('/') + 1);
            String result = normalize(parent.substring(0, folder) + relative);
            if (!zip && parent.startsWith("controlpacks/", start)) {
                int end = parent.indexOf('/', start + "controlpacks/".length());
                if (end >= 0 && !result.startsWith(parent.substring(0, end + 1))) {
                    throw new SecurityException("import 越出资源包 " + child);
                }
            }
            return result;
        }
        Path file = Path.of(parent);
        String result = normalize(file.resolveSibling(relative).toString());
        if (!watchedFile(result).startsWith(scope(file))) throw new SecurityException("import 越出包根 " + child);
        return result;
    }

    /** 资源更新由本端资源重载通知，归档内的所有节点共用外层文件的监听。 */
    static Path watchedFile(String canonical) {
        if (canonical.startsWith("zip:")) return Path.of(canonical.substring(4, canonical.indexOf("!/")));
        return isResource(canonical) ? null : Path.of(canonical);
    }

    byte[] read(String canonical) throws IOException {
        Path file = watchedFile(canonical);
        if (file == null) {
            ResourceProvider provider = resources.get();
            if (provider == null) throw new IOException("本端资源管理器尚未就绪");
            return limited(provider.open(ResourceLocation.parse(canonical)), canonical);
        }
        metadata(file);
        if (!canonical.startsWith("zip:")) return limited(Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS), canonical);
        try (var zip = new ZipFile(file.toFile())) {
            var entry = zip.getEntry(canonical.substring(canonical.indexOf("!/") + 2));
            if (entry == null || entry.isDirectory()) throw new FileNotFoundException(canonical);
            return limited(zip.getInputStream(entry), canonical);
        }
    }

    /** 检查版本和加载正文共用同一套路径校验，已发布的文件也可能被替换成链接。 */
    private Metadata metadata(Path file) throws IOException {
        checkVisible(file);
        if (!file.equals(file.toRealPath())) throw new SecurityException("文件已越界或身份发生变化 " + file);
        var attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile()) throw new FileNotFoundException(file.toString());
        return new Metadata(attributes.lastModifiedTime(), attributes.size(), attributes.fileKey(), attributes.creationTime());
    }

    private static byte[] limited(InputStream stream, String name) throws IOException {
        try (stream) {
            byte[] data = stream.readNBytes(MAX_BYTES + 1);
            if (data.length > MAX_BYTES) throw new IOException("文件超过 4 MiB " + name);
            return data;
        }
    }

    private Path disk(String name) {
        Path path = root.resolve(name).normalize();
        checkVisible(path);
        Path actual = real(path);
        checkVisible(actual);
        if (!scope(path).equals(scope(actual))) throw new SecurityException("文件别名越出所属包根 " + name);
        return actual;
    }

    // 数据库私有缓存按账号隔离，不作为普通文件来源。
    private void checkVisible(Path path) {
        if (!path.startsWith(root) || !path.equals(path.normalize())
                || !path.equals(root) && path.getName(root.getNameCount()).toString().equalsIgnoreCase("cache")) {
            throw new SecurityException("文件越出可读范围 " + path);
        }
    }

    private Path scope(Path path) {
        Path local = root.relativize(path);
        if (local.getNameCount() < 2) return root;
        String group = local.getName(0).toString();
        return group.equalsIgnoreCase("builtin") || group.equalsIgnoreCase("custom")
                ? root.resolve(local.subpath(0, 2)) : root;
    }

    /** 文件删除后仍可按原路径查询节点。解析最近的现存祖先，避免链接绕过根目录检查。 */
    private static Path real(Path path) {
        Path existing = path;
        while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) existing = existing.getParent();
        if (existing == null) throw new IllegalArgumentException("文件系统根不存在 " + path);
        try {
            return existing.toRealPath().resolve(existing.relativize(path));
        } catch (IOException failure) {
            throw new IllegalArgumentException("无法解析文件真实路径 " + path, failure);
        }
    }

    private static String archive(Path file, String entry) {
        return "zip:" + file + "!/" + inner(entry);
    }

    private static boolean isResource(String name) {
        int colon = name.indexOf(':');
        // Windows 盘符与命名空间都带冒号。
        return colon >= 0 && !(colon == 1 && name.length() > 2
                && (name.charAt(2) == '/' || name.charAt(2) == '\\') && Character.isLetter(name.charAt(0)));
    }

    private static String checked(String name) {
        if (name == null || name.isBlank() || name.indexOf('\0') >= 0 || name.startsWith("@/")) {
            throw new IllegalArgumentException("文件路径无效 " + name);
        }
        return name.replace('\\', '/');
    }

    private static String inner(String path) {
        if (path.isBlank() || path.startsWith("/") || path.contains(":")) {
            throw new IllegalArgumentException("包内路径无效 " + path);
        }
        var parts = new ArrayDeque<String>();
        for (String part : path.split("/")) {
            if (part.isEmpty() || part.equals(".")) continue;
            if (part.equals("..")) {
                if (parts.isEmpty()) throw new SecurityException("文件越出包根 " + path);
                parts.removeLast();
            } else {
                parts.addLast(part);
            }
        }
        if (parts.isEmpty()) throw new IllegalArgumentException("包内路径缺少文件名 " + path);
        return String.join("/", parts);
    }
}

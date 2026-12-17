package org.blackhuhu.commandsystem.subsystem.database.file_source;

import com.google.common.hash.Hashing;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.WinBase;
import com.sun.jna.platform.win32.WinDef;
import com.sun.jna.platform.win32.WinNT;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.api.database.command_system.CacheFiles;
import org.blackhuhu.commandsystem.util.infrastructure.ProducerStamp;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.regex.Pattern;

/** 为数据库的磁盘文件根核验路径、读取快照并跟踪版本。 */
final class FileSources {
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final Pattern DEVICE = Pattern.compile("(?i)CON|PRN|AUX|NUL|CONIN\\$|CONOUT\\$|CLOCK\\$|(?:COM|LPT)[0-9¹²³]");
    // base 固定在项目目录，root 限制为本次允许读取的实际目录。
    private final Path base;
    private final Path root;
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    private FileSources(Path base, Path root) {
        this.base = base.toAbsolutePath().normalize();
        this.root = root.toAbsolutePath().normalize();
    }

    /** 独立磁盘来源。保留项目根以逐层核验目录链接，枚举和请求均相对于本模块。 */
    static FileSources openDirectory(Path base, String directory) {
        base = base.toAbsolutePath().normalize();
        Path root = base.resolve(directory).normalize();
        if (!root.startsWith(base) || root.equals(base) || reserved(base.relativize(root).getName(0).toString())) {
            throw new IllegalArgumentException("无效的文件模块目录 " + directory);
        }
        return new FileSources(base, root);
    }

    static boolean validName(String name) {
        if (name == null || name.isBlank() || name.length() > 255 || !name.equals(name.strip())
                || name.endsWith(".") || name.chars().anyMatch(c -> Character.isISOControl(c)
                || "<>:\"/\\|?*".indexOf(c) >= 0)) return false;
        int dot = name.indexOf('.');
        String stem = dot < 0 ? name : name.substring(0, dot).stripTrailing();
        return !DEVICE.matcher(stem).matches();
    }

    /** 监听可以早于文件创建。现存祖先须逐级核验，禁止目录连接、短文件名等别名越界。 */
    Path watchPath(String internal) {
        if (internal == null) throw new IllegalArgumentException("缺少文件键");
        for (String segment : internal.split("/", -1)) {
            if (!validName(segment)) throw new IllegalArgumentException("非法相对文件键 " + internal);
        }
        try {
            return checkedLocal(root.resolve(internal), true);
        } catch (IOException failure) {
            throw new UncheckedIOException("无法核对监听路径", failure);
        }
    }

    /** 不跟随链接，不读取正文或展开归档。仅枚举当前来源下的文件。 */
    List<String> fileKeys() throws IOException {
        return fileKeys(ignored -> Optional.empty());
    }

    /** 根目录传空串。动态分支列当前目录，固定分支只探测指定子项，空集合跳过整棵子树。 */
    List<String> fileKeys(Function<String, Optional<Set<String>>> children) throws IOException {
        var pending = new ArrayDeque<Path>();
        var keys = new ArrayList<String>();
        pending.add(root);
        while (!pending.isEmpty()) {
            Path folder = pending.removeFirst();
            var names = children.apply(relativeKey(folder));
            if (names.isPresent() && names.get().isEmpty()) continue;
            try {
                checkedLocal(folder, false);
                if (names.isPresent()) {
                    for (String name : names.get()) {
                        if (!validName(name)) continue;
                        try {
                            Path file = folder.resolve(name);
                            scanChild(file, true, pending, keys);
                        } catch (InvalidPathException ignored) {
                            // 本机文件系统不能表示的固定段不可能命中。
                        }
                    }
                    continue;
                }
                try (var entries = Files.newDirectoryStream(folder)) {
                    for (Path file : entries) {
                        if (validName(file.getFileName().toString())) {
                            scanChild(file, false, pending, keys);
                        }
                    }
                }
            } catch (NoSuchFileException ignored) {
                // 未安装的包和扫描中被移除的目录都不提供文件。
            }
        }
        keys.sort(null);
        return List.copyOf(keys);
    }

    private String relativeKey(Path path) {
        return root.relativize(path).toString().replace('\\', '/');
    }

    private void scanChild(Path file, boolean fixed, ArrayDeque<Path> pending, List<String> keys) throws IOException {
        try {
            BasicFileAttributes attrs = localAttributes(file);
            // 直接探测可能命中短文件名或大小写别名，目录枚举已给出磁盘上的实际名称。
            if (fixed) checkedName(file);
            if (attrs.isDirectory()) pending.add(file);
            else if (attrs.isRegularFile()) keys.add(relativeKey(file));
        } catch (SecurityException | IllegalArgumentException | NoSuchFileException | AccessDeniedException ignored) {
            // 跳过链接、别名、重解析点和刚刚消失的文件。
        }
    }

    /** 缓存和旧版私有目录不能作为新的公开来源。只检查项目直属目录。 */
    static boolean reserved(String first) {
        return first.equalsIgnoreCase(CacheFiles.KEY)
                || first.equalsIgnoreCase("controlpacks")
                || first.equalsIgnoreCase("custom") || first.equalsIgnoreCase("builtin");
    }

    static BasicFileAttributes localAttributes(Path path) throws IOException {
        var attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        // Windows 目录连接可以同时是目录和重解析点。
        if (attrs.isSymbolicLink() || attrs.isOther()) throw new SecurityException("禁止访问文件链接或特殊文件");
        if (attrs.isRegularFile() && links(path) != 1) throw new SecurityException("禁止访问多重硬链接文件");
        return attrs;
    }

    /** 硬链接不会改变真实路径，须单独检查。同一文件的其他名字可能位于私有目录。 */
    private static int links(Path path) throws IOException {
        if (path.getFileSystem().supportedFileAttributeViews().contains("unix")) {
            return (int) Files.getAttribute(path, "unix:nlink", LinkOption.NOFOLLOW_LINKS);
        }
        if (!path.getFileSystem().getSeparator().equals("\\")) throw new IOException("无法核验文件链接数");
        Kernel32 kernel = Kernel32.INSTANCE;
        var handle = kernel.CreateFile(path.toString(), WinNT.FILE_READ_ATTRIBUTES,
                WinNT.FILE_SHARE_READ | WinNT.FILE_SHARE_WRITE | WinNT.FILE_SHARE_DELETE,
                null, WinNT.OPEN_EXISTING, WinNT.FILE_FLAG_OPEN_REPARSE_POINT, null);
        if (WinBase.INVALID_HANDLE_VALUE.equals(handle)) throw new AccessDeniedException(path.toString());
        try {
            var info = new WinBase.FILE_STANDARD_INFO();
            if (!kernel.GetFileInformationByHandleEx(handle, WinBase.FileStandardInfo,
                    info.getPointer(), new WinDef.DWORD(info.size()))) {
                throw new IOException("无法核验文件链接数 " + kernel.GetLastError());
            }
            info.read();
            return info.NumberOfLinks;
        } finally {
            kernel.CloseHandle(handle);
        }
    }

    private Path checkedLocal(Path path, boolean allowMissing) throws IOException {
        if (!path.startsWith(root) || !path.equals(path.normalize())) {
            throw new SecurityException("文件越出可读范围");
        }
        Path actual = base;
        for (int depth = base.getNameCount(); depth <= path.getNameCount(); depth++) {
            Path part = depth == base.getNameCount() ? base : actual.resolve(path.getName(depth - 1));
            try {
                BasicFileAttributes attrs = localAttributes(part);
                if (depth < path.getNameCount() && !attrs.isDirectory()) {
                    throw new IllegalArgumentException("不能进入普通文件内部");
                }
                if (allowMissing && depth == path.getNameCount() && !attrs.isRegularFile()) {
                    throw new IllegalArgumentException("路径未指向普通文件");
                }
                actual = checkedName(part);
            } catch (NoSuchFileException missing) {
                if (allowMissing) return path;
                throw missing;
            }
        }
        return actual;
    }

    private Path checkedName(Path part) throws IOException {
        Path actual = part.toRealPath();
        if (!part.equals(actual)) throw new SecurityException("不允许使用路径别名");
        if (part.getNameCount() > base.getNameCount()
                && !part.getFileName().toString().equals(actual.getFileName().toString())) {
            throw new IllegalArgumentException("文件键大小写与实际路径不符");
        }
        return actual;
    }

    /** 同一来源的别名共用一个入口。这里只保存文件身份和判新信息，正文及成品归数据库缓存管理。 */
    Entry source(String fullKey) {
        int split = fullKey.indexOf(':');
        if (split <= 0 || fullKey.substring(0, split).isBlank()) throw new IllegalArgumentException("缺少文件来源键");
        Path file = watchPath(fullKey.substring(split + 1));
        String name = base.relativize(file).toString().replace('\\', '/');
        String key = fullKey.substring(0, split + 1) + name;
        return entries.computeIfAbsent(key, ignored -> new Entry(key, file));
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

    /** 由 Cache 在后台检查文件版本和内容指纹。 */
    final class Entry implements Cache.PersistentSource<FileSource.Snapshot> {
        private final String key;
        private final Path file;
        private final ProducerStamp clock = new ProducerStamp();
        private final AtomicBoolean changed = new AtomicBoolean();
        private Identity identity = new Identity();
        private Metadata metadata;
        private Revision revision;
        private String fingerprint;

        private Entry(String key, Path file) {
            this.key = key;
            this.file = file;
        }

        @Override public String key() { return key; }

        Path path() {
            return file;
        }

        void forget() { entries.remove(key, this); }

        /** 文件监听先使原戳失效，即使时间与大小完全没变。 */
        void invalidate() {
            // 监听线程不等待后台的元数据查询或指纹复核。
            changed.set(true);
        }

        @Override public synchronized Stamp stamp() throws IOException {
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
            if (changed.getAndSet(false) || revision == null) {
                clock.now();
                revision = new Revision(clock.value());
                fingerprint = null;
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
            byte[] bytes = read(file);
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

    byte[] read(Path file) throws IOException {
        metadata(file);
        return limited(Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS), file.toString());
    }

    /** 检查版本和加载正文共用同一套路径校验，已发布的文件也可能被替换成链接。 */
    private Metadata metadata(Path file) throws IOException {
        checkedLocal(file, false);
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
}

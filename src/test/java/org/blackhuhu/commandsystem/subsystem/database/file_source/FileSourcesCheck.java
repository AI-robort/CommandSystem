package org.blackhuhu.commandsystem.subsystem.database.file_source;

import com.sun.jna.platform.win32.Kernel32;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceProvider;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.codec.JavaDataCodec;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.subsystem.database.cache.CacheImpl;
import org.blackhuhu.commandsystem.subsystem.database.path.PathTree;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;

/** 真实磁盘和 ZIP 输入，加上可替换的本端资源管理器。 */
public final class FileSourcesCheck {
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("file-web-sources-");
        try {
            var files = new FileSources(root, () -> ResourceProvider.EMPTY);
            Path pack = Files.createDirectories(root.resolve("custom/demo"));
            Path file = Files.writeString(pack.resolve("lib.txt"), "1");
            String id = files.normalize("custom/demo/./lib.txt");
            check(id.equals(files.normalize(file.toString())));
            check(id.equals(files.resolve(files.normalize("custom/demo/ui/main.txt"), "..\\lib.txt")));
            check(FileSources.watchedFile(id).equals(file.toRealPath()));
            check(new String(files.read(id), UTF_8).equals("1"));
            Files.delete(file);
            check(id.equals(files.normalize("custom/demo/lib.txt")));
            expect(IOException.class, () -> files.read(id));
            expect(IllegalArgumentException.class, () -> files.normalize("  "));
            expect(IllegalArgumentException.class, () -> files.resolve(id, "other:lib.txt"));
            expect(SecurityException.class, () -> files.normalize("../lib.txt"));
            expect(SecurityException.class, () -> files.resolve(id, "../demo2/lib.txt"));
            expect(SecurityException.class, () -> files.resolve(files.normalize("builtin/a/a.txt"), "../b/b.txt"));
            Path secret = Files.writeString(Files.createDirectories(root.resolve("cache/server")).resolve("private.txt"), "x");
            expect(SecurityException.class, () -> files.normalize("cache/server/private.txt"));
            expect(SecurityException.class, () -> files.source("assets:cache/server/private.txt"));
            expect(SecurityException.class, () -> files.source("assets:../outside.txt"));
            expect(SecurityException.class, () -> files.normalize("ui/../CaChE/server/private.txt"));
            expect(SecurityException.class, () -> files.normalize("zip:cache/server/items.zip!/private.txt"));
            expect(SecurityException.class, () -> files.read(secret.toString()));
            expect(SecurityException.class, () -> files.resolve(files.normalize("ui/main.txt"), "../cache/server/private.txt"));
            Path copy = Files.write(root.resolve("plain.dat"), new byte[]{12});
            byte[] value = files.read(files.normalize("plain.dat"));
            value[0] = 1;
            check(files.read(copy.toRealPath().toString())[0] == 12);
            Files.write(copy, new byte[(4 << 20) + 1]);
            expect(IOException.class, () -> files.read(copy.toRealPath().toString()));

            Path archive = root.resolve("custom/demo.zip");
            try (var output = new ZipOutputStream(Files.newOutputStream(archive))) {
                output.putNextEntry(new ZipEntry("lib.txt"));
                output.write("2".getBytes(UTF_8));
                output.putNextEntry(new ZipEntry("large.txt"));
                output.write(new byte[4 * 1024 * 1024 + 1]);
            }
            String zipped = files.normalize("zip:custom/demo.zip!/lib.txt");
            check(zipped.equals(files.normalize("custom/demo.zip/lib.txt")));
            check(zipped.equals(files.resolve(files.normalize("custom/demo.zip/ui/main.txt"), "../lib.txt")));
            check(FileSources.watchedFile(zipped).equals(archive.toRealPath()));
            check(new String(files.read(zipped), UTF_8).equals("2"));
            var item = files.source("assets:zip:custom/demo.zip!/lib.txt");
            check(item == files.source("assets:custom/demo.zip/lib.txt"));
            check(new String(item.load(item.stamp()).toCompletableFuture().join().bytes(), UTF_8).equals("2"));
            expect(IOException.class, () -> files.read(files.resolve(zipped, "large.txt")));
            expect(SecurityException.class, () -> files.resolve(zipped, "../outside.txt"));
            expect(SecurityException.class, () -> files.normalize("custom/demo.zip/../outside.txt"));

            String resource = files.normalize("Demo:ControlPacks/Test/ui/./main.txt");
            check(resource.equals("demo:controlpacks/test/ui/main.txt"));
            check(FileSources.watchedFile(resource) == null);
            check(files.resolve(resource, "../lib.txt").equals("demo:controlpacks/test/lib.txt"));
            expect(SecurityException.class, () -> files.resolve(resource, "../../other/lib.txt"));
            expect(IOException.class, () -> files.read(resource));
            var scoped = new FileSources(root, () -> new ResourceProvider() {
                @Override
                public Optional<Resource> getResource(ResourceLocation location) {
                    return Optional.empty();
                }

                @Override
                public InputStream open(ResourceLocation location) {
                    return new ByteArrayInputStream(location.toString().getBytes(UTF_8));
                }
            });
            check(new String(scoped.read(resource), UTF_8).equals(resource));
            versions(root, files);
            invalidatedWhileReading(root, resource);
            localRoots(root.resolve("local"));
            System.out.println("FileSourcesCheck passed");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
    }

    private static void localRoots(Path base) throws Exception {
        for (String pack : new String[]{null, "", " ", ".", "..", "../foo", "/foo", "a\\b", "a:b", "a/b",
                "pack.", "test ", "NUL", "aux.txt", "com1.dat", "LPT¹", "CONIN$", "foo|bar", "CONTRO~1"}) {
            check(!FileSources.validPack(pack));
        }
        check(FileSources.validPack("控制包_1.2-beta"));
        expect(IllegalArgumentException.class, () -> FileSources.openPack(base, ".."));
        expect(IllegalArgumentException.class, () -> FileSources.openPack(base, null));
        for (String invalid : List.of("", "cache", "Cache/server", "builtin", "custom", "controlpacks", "../outside"))
            expect(IllegalArgumentException.class, () -> FileSources.openDirectory(base, invalid));
        Path local = base.resolve("module");
        var ordinary = FileSources.openDirectory(base, "module");
        var pack = FileSources.openPack(base, "控制包");
        check(ordinary.fileKeys().isEmpty() && pack.fileKeys().isEmpty() && Files.notExists(base));
        Path packs = base.resolve("controlpacks");
        Path page = packs.resolve("控制包/ui/page.txt");
        check(pack.watchPath("ui/page.txt").equals(page) && Files.notExists(packs));
        expect(IOException.class, () -> pack.source("pack:ui/page.txt").stamp());
        Path secret = Files.writeString(Files.createDirectories(base.resolve("cache")).resolve("private.txt"), "hidden");
        Files.createDirectories(page.getParent());
        Files.writeString(page, "same");
        Files.writeString(Files.createDirectories(packs.resolve("other/ui")).resolve("page.txt"), "same");
        Files.writeString(Files.createDirectories(local.resolve("ui")).resolve("x.txt"), "data");
        Files.writeString(local.resolve("a.zip"), "opaque");
        for (String path : new String[]{"", ".", "..", "ui//x.txt", "./ui/x.txt", "ui/../ui/x.txt", "/x",
                "C:/x", "C:x", "ui\\x.txt", "ui/x.txt/", "ui/x.txt:stream", "ui/AUX", "cache./x",
                "zip:a.zip!/x", "a.zip/file", "demo:resource", secret.toAbsolutePath().toString()}) {
            expect(IllegalArgumentException.class, () -> ordinary.watchPath(path));
            expect(IllegalArgumentException.class, () -> ordinary.source("local:" + path));
        }
        for (String path : List.of("../cache/private.txt", "../controlpacks/other/ui/page.txt")) {
            expect(IllegalArgumentException.class, () -> ordinary.watchPath(path));
            expect(IllegalArgumentException.class, () -> ordinary.source("local:" + path));
        }
        expect(SecurityException.class, () -> ordinary.read(secret.toString()));
        expect(SecurityException.class, () -> ordinary.read("zip:" + local.resolve("a.zip") + "!/x"));
        expect(SecurityException.class, () -> ordinary.read("demo:resource"));
        check(ordinary.fileKeys().equals(List.of("a.zip", "ui/x.txt")));
        if (base.getFileSystem().getSeparator().equals("\\")) {
            if (Files.exists(local.resolve("ui/X.txt"))) {
                expect(IllegalArgumentException.class, () -> ordinary.watchPath("ui/X.txt"));
            }
            char[] buffer = new char[1024];
            int length = Kernel32.INSTANCE.GetShortPathName(packs.toString(), buffer, buffer.length);
            if (length > 0 && length < buffer.length) {
                String alias = Path.of(new String(buffer, 0, length)).getFileName().toString();
                expect(IllegalArgumentException.class, () -> FileSources.openDirectory(base, "controlpacks"));
                if (!alias.equalsIgnoreCase("controlpacks")) {
                    var shortRoot = FileSources.openDirectory(base, alias);
                    expect(SecurityException.class, () -> shortRoot.watchPath("other/ui/page.txt"));
                }
                check(ordinary.fileKeys(folder -> Optional.of(Set.of(alias))).isEmpty());
            }
        }
        check(pack.fileKeys().equals(List.of("ui/page.txt")) && pack.watchPath("ui/page.txt").equals(page));
        check(pack.fileKeys(folder -> Optional.of(Set.of(folder.isEmpty() ? "ui" : "page.txt")))
                .equals(List.of("ui/page.txt")));
        var a = pack.source("pack:ui/page.txt");
        var b = FileSources.openPack(base, "other").source("pack:ui/page.txt");
        check(!a.key().equals(b.key()));
        if (Files.exists(packs.resolve("OTHER"))) {
            expect(IllegalArgumentException.class, () -> FileSources.openPack(base, "OTHER").watchPath("ui/page.txt"));
        }
        try (var cache = new CacheImpl(base.resolve("cache/products"))) {
            var recipe = new Recipe();
            baked(cache, a, recipe, "same", 1);
            baked(cache, b, recipe, "same", 2);
        }
        prunedScan(local, ordinary);
        Files.writeString(Files.createDirectories(local.resolve("cache")).resolve("local.txt"), "inside");
        check(ordinary.fileKeys().contains("cache/local.txt"));
        check(ordinary.watchPath("cache/local.txt").equals(local.resolve("cache/local.txt")));
        localLinks(local, ordinary, secret);
    }

    private static void prunedScan(Path base, FileSources files) throws IOException {
        Files.writeString(Files.createDirectories(base.resolve("ui/help/pages")).resolve("index.html"), "html");
        Files.writeString(Files.createDirectories(base.resolve("other/nested")).resolve("ignored.txt"), "skip");

        check(files.fileKeys(folder -> Optional.of(Set.of())).isEmpty());
        var visited = new HashSet<String>();
        var fixed = files.fileKeys(folder -> {
            check(visited.add(folder));
            return switch (folder) {
                case "" -> Optional.of(Set.of("ui", "UI", "absent", "cache", "controlpacks", "CACHE", "AUX"));
                case "ui" -> Optional.of(Set.of("x.txt", "X.txt", "missing.html"));
                default -> throw new AssertionError("不应进入未指定或未授权的目录 " + folder);
            };
        });
        check(visited.equals(Set.of("", "ui")) && fixed.equals(List.of("ui/x.txt")));

        // 固定子项不可绕过逐层选择，即使拼出的完整路径本来允许读取。
        check(files.fileKeys(folder -> Optional.of(Set.of("", ".", "..", "ui/x.txt", "ui\\x.txt",
                "ui/../a.zip", base.resolve("a.zip").toAbsolutePath().toString()))).isEmpty());

        visited.clear();
        var mixed = files.fileKeys(folder -> {
            check(visited.add(folder));
            return switch (folder) {
                case "", "ui" -> Optional.empty();
                case "ui/help" -> Optional.of(Set.of("pages"));
                case "ui/help/pages" -> Optional.of(Set.of("index.html"));
                case "other" -> Optional.of(Set.of());
                default -> throw new AssertionError("不应枚举已剪枝的目录 " + folder);
            };
        });
        check(visited.equals(Set.of("", "ui", "ui/help", "ui/help/pages", "other")));
        check(mixed.equals(List.of("a.zip", "ui/help/pages/index.html", "ui/x.txt")));
        check(files.fileKeys().contains("other/nested/ignored.txt"));

        var tree = new PathTree<String>();
        tree.register("ui/x.txt", "fixed", true);
        tree.register("other/**/<name>.txt", "lazy", false);
        check(tree.children("").orElseThrow().equals(Set.of("ui")));
        check(files.fileKeys(tree::children).equals(List.of("ui/x.txt")));
        tree.register("<dir>/help/**/<name>.html", "recursive", true);
        check(tree.children("").isEmpty());
        check(tree.children("ui").orElseThrow().equals(Set.of("x.txt", "help")));
        check(tree.children("other/nested").orElseThrow().isEmpty());
        check(files.fileKeys(tree::children).stream().filter(path -> tree.find(path) != null).toList()
                .equals(List.of("ui/help/pages/index.html", "ui/x.txt")));
    }

    private static void localLinks(Path base, FileSources files, Path secret) throws IOException {
        Path link = base.resolve("ui/other.txt");
        Files.writeString(link, "old");
        var previous = files.source("local:ui/other.txt");
        previous.stamp();
        Files.delete(link);
        try {
            Files.createLink(link, secret);
        } catch (UnsupportedOperationException | FileSystemException unsupported) {
            System.out.println("跳过硬链接创建检查 " + unsupported.getMessage());
        }
        if (Files.exists(link)) {
            expect(SecurityException.class, previous::stamp);
            expect(SecurityException.class, () -> files.watchPath("ui/other.txt"));
            expect(SecurityException.class, () -> files.source("local:ui/other.txt"));
            check(!files.fileKeys().contains("ui/other.txt"));
            check(files.fileKeys(folder -> Optional.of(Set.of(folder.isEmpty() ? "ui" : "other.txt"))).isEmpty());
            Files.delete(link);
        }

        Path alias = base.resolve("shortcut");
        try {
            Files.createSymbolicLink(alias, secret.getParent());
        } catch (UnsupportedOperationException | FileSystemException unsupported) {
            System.out.println("跳过符号链接创建检查 " + unsupported.getMessage());
            return;
        }
        expect(SecurityException.class, () -> files.watchPath("shortcut/private.txt"));
        check(!files.fileKeys().contains("shortcut/private.txt"));
        check(files.fileKeys(folder -> Optional.of(Set.of(folder.isEmpty() ? "shortcut" : "private.txt"))).isEmpty());
        Path pack = Files.createDirectory(base.getParent().resolve("controlpacks/temp"));
        Path file = Files.writeString(pack.resolve("private.txt"), "ok");
        var selected = FileSources.openPack(base.getParent(), "temp");
        var entry = selected.source("pack:private.txt");
        Stamp before = entry.stamp();
        Files.delete(file);
        Files.delete(pack);
        Files.createSymbolicLink(pack, secret.getParent());
        expect(SecurityException.class, entry::stamp);
        expect(SecurityException.class, () -> entry.fingerprint(before));
        expect(SecurityException.class, selected::fileKeys);
        expect(SecurityException.class, () -> selected.watchPath("private.txt"));
    }

    private static final class Recipe implements Cache.PersistentBaker<FileSource.Snapshot, String>, JavaDataCodec<String> {
        final AtomicInteger calls = new AtomicInteger();

        @Override public DataType productType() { return new DataType("test:file", 1); }
        @Override public JavaDataCodec<String> codec() { return this; }
        @Override public Class<String> javaType() { return String.class; }
        @Override public byte[] encodeJava(String value) { return value.getBytes(UTF_8); }
        @Override public String decodeJava(byte[] bytes) { return new String(bytes, UTF_8); }
        @Override public String bake(FileSource.Snapshot file) {
            calls.incrementAndGet();
            return new String(file.bytes(), UTF_8);
        }
    }

    private static void versions(Path root, FileSources files) throws Exception {
        Path directory = root.resolve("cache/versions");
        String key = "assets:custom/demo/data.txt";
        Path file = root.resolve("custom/demo/data.txt");
        FileTime start = FileTime.fromMillis(1_700_000_000_000L);
        Files.setLastModifiedTime(Files.writeString(file, "one"), start);
        var source = files.source(key);
        check(source == files.source("assets:custom/./demo/data.txt") && key.equals(source.key()));
        var recipe = new Recipe();
        try (var cache = new CacheImpl(directory)) {
            var first = cache.read(source).toCompletableFuture().get(10, TimeUnit.SECONDS);
            baked(cache, source, recipe, "one", 1);
            baked(cache, source, recipe, "one", 1);
            Files.setLastModifiedTime(Files.writeString(file, "two"), FileTime.fromMillis(start.toMillis() + 10_000));
            check(!first.stamp().same(source.stamp()));
            expect(IOException.class, () -> source.fingerprint(first.stamp()));
            stale(source, first.stamp());
            baked(cache, source, recipe, "two", 2);

            // 回退到第一版的时间，两次相同时间对应的内容仍然不同。
            Files.setLastModifiedTime(Files.writeString(file, "abc"), start);
            baked(cache, source, recipe, "abc", 3);
            Files.setLastModifiedTime(Files.writeString(file, "long"), start);
            baked(cache, source, recipe, "long", 4);
            var beforeEvent = source.stamp();
            Files.setLastModifiedTime(Files.writeString(file, "same"), start);
            source.invalidate();
            check(!source.stamp().same(beforeEvent));
            baked(cache, source, recipe, "same", 5);
            var updated = cache.read(source).toCompletableFuture().get(10, TimeUnit.SECONDS);
            check(updated.identity() == first.identity() && new String(first.bytes(), UTF_8).equals("one"));
            updated.bytes()[0] = 0;
            check(new String(updated.bytes(), UTF_8).equals("same"));

            Object oldKey = Files.readAttributes(file, BasicFileAttributes.class).fileKey();
            Path replacement = Files.setLastModifiedTime(Files.writeString(file.resolveSibling("replace.txt"), "same"), start);
            Files.move(replacement, file, StandardCopyOption.REPLACE_EXISTING);
            if (oldKey != null && !oldKey.equals(Files.readAttributes(file, BasicFileAttributes.class).fileKey())) {
                check(!updated.stamp().same(source.stamp()));
                check(cache.read(source).toCompletableFuture().join().identity() != updated.identity());
            }
            Files.delete(file);
            expect(IOException.class, source::stamp);
            Files.setLastModifiedTime(Files.writeString(file, "same"), start);
            check(cache.read(source).toCompletableFuture().join().identity() != updated.identity());
        }
        // 重启后只能按稳定来源键和实际内容复用，不能依赖运行期戳、文件大小或修改时间。
        try (var cache = new CacheImpl(directory)) {
            baked(cache, new FileSources(root, () -> ResourceProvider.EMPTY).source(key), recipe, "same", 5);
            Files.setLastModifiedTime(Files.writeString(file, "diff"), start);
            baked(cache, new FileSources(root, () -> ResourceProvider.EMPTY).source(key), recipe, "diff", 6);
            baked(cache, files.source("other:custom/demo/data.txt"), recipe, "diff", 7);
        }
    }

    private static void baked(Cache cache, FileSources.Entry entry, Recipe recipe, String expected, int count)
            throws Exception {
        String actual = cache.bake(entry, recipe).toCompletableFuture().get(10, TimeUnit.SECONDS);
        check(actual.equals(expected) && recipe.calls.get() == count);
    }

    private static void invalidatedWhileReading(Path root, String resource) throws IOException {
        var active = new AtomicReference<FileSources.Entry>();
        var files = new FileSources(root, () -> new ResourceProvider() {
            @Override public Optional<Resource> getResource(ResourceLocation location) { return Optional.empty(); }
            @Override public InputStream open(ResourceLocation location) {
                active.get().invalidate();
                return new ByteArrayInputStream(new byte[]{1});
            }
        });
        var entry = files.source("assets:" + resource);
        active.set(entry);
        stale(entry, entry.stamp());
    }

    private static void stale(FileSources.Entry entry, Stamp stamp) {
        try {
            entry.load(stamp).toCompletableFuture().join();
            throw new AssertionError("不能交付失效版本");
        } catch (CompletionException expected) {
            check(expected.getCause() instanceof IOException);
        }
    }

    private static void check(boolean valid) {
        if (!valid) throw new AssertionError("文件来源或身份不一致");
    }

    @FunctionalInterface
    private interface Attempt {
        void run() throws IOException;
    }

    private static void expect(Class<? extends Exception> type, Attempt action) throws IOException {
        try {
            action.run();
        } catch (IOException | RuntimeException failure) {
            if (type.isInstance(failure)) return;
            throw failure;
        }
        throw new AssertionError("应抛出 " + type.getSimpleName());
    }
}

package org.blackhuhu.commandsystem.subsystem.database.file_source;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceProvider;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.codec.JavaDataCodec;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.subsystem.database.cache.CacheImpl;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.Comparator;
import java.util.Optional;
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
            System.out.println("FileSourcesCheck passed");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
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

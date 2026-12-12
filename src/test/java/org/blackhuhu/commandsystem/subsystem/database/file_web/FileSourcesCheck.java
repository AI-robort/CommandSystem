package org.blackhuhu.commandsystem.subsystem.database.file_web;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceProvider;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;

/** 真实磁盘和 ZIP 输入，加上可替换的本端资源管理器。 */
public final class FileSourcesCheck {
    public static void main(String[] args) throws IOException {
        Path root = Files.createTempDirectory("file-web-sources-");
        try {
            var files = new FileSources(root, () -> ResourceProvider.EMPTY);
            Path pack = Files.createDirectories(root.resolve("custom/demo"));
            Path file = Files.writeString(pack.resolve("lib.lua"), "return 1");
            String id = files.normalize("custom/demo/./lib.lua");
            check(id.equals(files.normalize(file.toString())));
            check(id.equals(files.resolve(files.normalize("custom/demo/ui/main.lua"), "..\\lib.lua")));
            check(FileSources.watchedFile(id).equals(file.toRealPath()));
            check(new String(files.read(id), UTF_8).equals("return 1"));
            Files.delete(file);
            check(id.equals(files.normalize("custom/demo/lib.lua")));
            expect(IOException.class, () -> files.read(id));
            expect(IllegalArgumentException.class, () -> files.normalize("  "));
            expect(IllegalArgumentException.class, () -> files.resolve(id, "other:lib.lua"));
            expect(SecurityException.class, () -> files.normalize("../lib.lua"));
            expect(SecurityException.class, () -> files.resolve(id, "../demo2/lib.lua"));
            expect(SecurityException.class, () -> files.resolve(files.normalize("builtin/a/a.lua"), "../b/b.lua"));
            Path secret = Files.writeString(Files.createDirectories(root.resolve("cache/server")).resolve("private.lua"), "x");
            expect(SecurityException.class, () -> files.normalize("cache/server/private.lua"));
            expect(SecurityException.class, () -> files.normalize("ui/../CaChE/server/private.lua"));
            expect(SecurityException.class, () -> files.normalize("zip:cache/server/items.zip!/private.lua"));
            expect(SecurityException.class, () -> files.read(secret.toString()));
            expect(SecurityException.class, () -> files.resolve(files.normalize("ui/main.lua"), "../cache/server/private.lua"));
            Path copy = Files.write(root.resolve("plain.dat"), new byte[]{12});
            byte[] value = files.read(files.normalize("plain.dat"));
            value[0] = 1;
            check(files.read(copy.toRealPath().toString())[0] == 12);
            Files.write(copy, new byte[(4 << 20) + 1]);
            expect(IOException.class, () -> files.read(copy.toRealPath().toString()));

            Path archive = root.resolve("custom/demo.zip");
            try (var output = new ZipOutputStream(Files.newOutputStream(archive))) {
                output.putNextEntry(new ZipEntry("lib.lua"));
                output.write("return 2".getBytes(UTF_8));
                output.putNextEntry(new ZipEntry("large.lua"));
                output.write(new byte[4 * 1024 * 1024 + 1]);
            }
            String zipped = files.normalize("zip:custom/demo.zip!/lib.lua");
            check(zipped.equals(files.normalize("custom/demo.zip/lib.lua")));
            check(zipped.equals(files.resolve(files.normalize("custom/demo.zip/ui/main.lua"), "../lib.lua")));
            check(FileSources.watchedFile(zipped).equals(archive.toRealPath()));
            check(new String(files.read(zipped), UTF_8).equals("return 2"));
            expect(IOException.class, () -> files.read(files.resolve(zipped, "large.lua")));
            expect(SecurityException.class, () -> files.resolve(zipped, "../outside.lua"));
            expect(SecurityException.class, () -> files.normalize("custom/demo.zip/../outside.lua"));

            Path wrapped = root.resolve("custom/wrapped.zip");
            try (var output = new ZipOutputStream(Files.newOutputStream(wrapped))) {
                for (String name : new String[]{"pack/pack.json", "pack/ui/main.html", "pack/lib.lua", "outside.lua"}) {
                    output.putNextEntry(new ZipEntry(name));
                    output.write(name.getBytes(UTF_8));
                }
            }
            String page = files.normalize("zip:custom/wrapped.zip!/pack/ui/main.html");
            expect(SecurityException.class, () -> files.resolve(page, "../../outside.lua"));
            check(new String(files.read(page), UTF_8).equals("pack/ui/main.html"));
            expect(SecurityException.class, () -> files.resolve(page, "../../outside.lua"));
            check(new String(files.read(files.resolve(page, "../lib.lua")), UTF_8).equals("pack/lib.lua"));
            check(new String(files.read(files.normalize("custom/wrapped.zip/outside.lua")), UTF_8).equals("outside.lua"));
            check(files.resolve(files.normalize("custom/demo.zip/ui/main.html"), "../lib.lua").equals(zipped));

            String resource = files.normalize("Demo:ControlPacks/Test/ui/./main.lua");
            check(resource.equals("demo:controlpacks/test/ui/main.lua"));
            check(FileSources.watchedFile(resource) == null);
            check(files.resolve(resource, "../lib.lua").equals("demo:controlpacks/test/lib.lua"));
            expect(SecurityException.class, () -> files.resolve(resource, "../../other/lib.lua"));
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
            System.out.println("FileSourcesCheck passed");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            }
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

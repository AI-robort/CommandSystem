package org.blackhuhu.commandsystem.subsystem.database.control_pack;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackBaker;
import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackRegistry.MethodInfo;
import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackRegistry.RenderInfo;
import org.blackhuhu.commandsystem.api.database.control_pack.render.ControlPackRenderBaker;
import org.blackhuhu.commandsystem.api.database.control_pack.render.ControlPackRenderBaker.Format;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.PackSelection;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.PackState;
import org.blackhuhu.commandsystem.subsystem.database.cache.ResourceCacheRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** 每轮都重建编解码器、注册表和工作队列。只保留配置根及真实磁盘缓存。 */
public final class PackCacheCheck {
    private static final String TYPE = "test.preview";
    private static final PackSelection A = selected("a");
    private static final PackSelection B = selected("b");
    private static final PackSelection C = selected("c");

    private static PackSelection selected(String name) {
        return new PackState("custom." + name).capture(() -> true);
    }

    private static final class Calls implements ControlPackRenderBaker {
        int created, values, summaries, lists, products;

        ControlPackRegistryImpl registry(Side side, String version, int format) {
            var registry = new ControlPackRegistryImpl(side);
            registry.registerMethod(new MethodInfo("value", version, "test"), () -> {
                created++;
                return (input, objects) -> {
                    values++;
                    String text = input.readText("value.txt").trim();
                    try { text += input.readText("optional.txt"); }
                    catch (FileNotFoundException missing) { /* 可选输入也应参与下次复核。 */ }
                    return objects.fromMap(Map.of("profile", Map.of("name", text, "list", List.of(Map.of("n", 1)))));
                };
            });
            registry.registerMethod(new MethodInfo("summary", "1", "test"), () -> {
                created++;
                return (input, objects) -> {
                    summaries++;
                    return objects.fromMap(Map.of("name", input.data("value").getObject("profile").getString("name")));
                };
            });
            if (side == Side.SERVER) {
                registry.registerRenderBaker(new RenderInfo(new Format(TYPE, format), "1", "test"), () -> {
                    created++;
                    return this;
                });
            }
            registry.freeze();
            return registry;
        }

        @Override public List<String> entries(ControlPackBaker.Input input) throws IOException {
            lists++;
            return input.files("items.v1");
        }

        @Override public void bake(String entry, ControlPackBaker.Input input, OutputStream output) throws IOException {
            products++;
            output.write(input.data("summary").getString("name").getBytes(StandardCharsets.UTF_8));
            output.write(input.readBytes(entry));
        }

        void expect(int v, int s, int l, int p) {
            require(values == v && summaries == s && lists == l && products == p,
                    "运行次数不符 " + List.of(values, summaries, lists, products) + "，预期 " + List.of(v, s, l, p));
            if (v + s + l + p == 0) require(created == 0, "磁盘命中不应构造烘焙器");
        }
    }

    private static final class Run implements AutoCloseable {
        final Calls calls = new Calls();
        final ResourceCacheRegistryImpl caches;
        final ControlPackRuntime runtime;

        Run(Path root) throws Exception { this(root, Side.SERVER, "1", 1); }

        Run(Path root, Side side, String version, int format) throws Exception {
            var codec = DataObjectTypeRegister.builtins().create();
            caches = new ResourceCacheRegistryImpl(side, root, codec);
            runtime = new ControlPackRuntime(root, () -> null, calls.registry(side, version, format), codec, caches);
            get(runtime.submit(() -> null));
            calls.expect(0, 0, 0, 0);
            caches.freeze();
            get(runtime.refresh());
        }

        DataObject summary() throws Exception { return get(runtime.read(A, "summary", null)); }

        RenderProducts.Product pin(PackSelection selection) throws Exception {
            return get(runtime.pin(selection, TYPE, "items.v1/main"));
        }

        void text(PackSelection selection, String text) throws Exception {
            require(text.equals(new String(pin(selection).bytes(), StandardCharsets.UTF_8)), "同名条目来源错误 " + text);
        }

        @Override public void close() {
            runtime.close();
            caches.close();
        }
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("control-pack-cache-");
        try {
            check(root);
            System.out.println("PackCacheCheck passed");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private static void check(Path root) throws Exception {
        Path a = directory(root, "a", "A");
        directory(root, "b", "B");
        Files.writeString(a.resolve("items.v1/other"), "2");
        archive(root, "wrapper");
        DataObject first;
        String hash;
        try (var run = new Run(root)) {
            first = run.summary();
            run.text(A, "A1");
            run.text(B, "B1");
            run.text(C, "C1");
            hash = run.pin(A).asset().sha256();
            get(run.runtime.refresh());
            run.calls.expect(3, 3, 3, 4);
        }
        try (var run = new Run(root)) {
            require(first.revision().equals(run.summary().revision()), "完整对象协议应保留原快照");
            run.text(A, "A1");
            run.calls.expect(0, 0, 0, 0);
        }
        Files.writeString(root.resolve("cache/server/objects").resolve(hash.substring(0, 2)).resolve(hash), "xx");
        try (var run = new Run(root)) {
            run.text(A, "A1");
            run.calls.expect(0, 0, 0, 1);
        }
        Files.writeString(a.resolve("items.v1/main"), "3");
        try (var run = new Run(root)) {
            run.text(A, "A3");
            run.calls.expect(0, 0, 0, 1);
        }
        Files.writeString(a.resolve("value.txt"), "A\n");
        try (var run = new Run(root)) {
            // 父级和外观继续命中，尽管子项及内部对象拥有新的随机修订号。
            require(first.revision().equals(run.summary().revision()), "相同字段内容应复用上级结果");
            run.calls.expect(1, 0, 0, 0);
        }
        Files.writeString(a.resolve("optional.txt"), "!");
        try (var run = new Run(root)) {
            run.text(A, "A!3");
            run.calls.expect(1, 1, 0, 2);
        }
        Files.delete(a.resolve("items.v1/other"));
        try (var run = new Run(root)) {
            try {
                get(run.runtime.pin(A, TYPE, "items.v1/other"));
                throw new AssertionError("旧磁盘成品不能恢复已删除条目的授权");
            } catch (ExecutionException expected) {
                if (!(expected.getCause() instanceof IOException)) throw expected;
            }
            run.calls.expect(0, 0, 1, 0);
        }
        archive(root, "another");
        try (var run = new Run(root)) {
            run.text(C, "C1");
            run.calls.expect(1, 1, 1, 1);
        }
        try (var run = new Run(root, Side.SERVER, "2", 1)) {
            run.text(B, "B1");
            run.calls.expect(3, 3, 0, 0);
        }
        try (var run = new Run(root, Side.SERVER, "2", 2)) {
            run.text(A, "A!3");
            run.calls.expect(0, 0, 3, 3);
        }
        try (var run = new Run(root, Side.CLIENT, "1", 1)) {
            run.calls.expect(0, 0, 0, 0);
            run.summary();
            run.calls.expect(1, 1, 0, 0);
        }
        try (var run = new Run(root, Side.CLIENT, "1", 1)) {
            require(run.summary().getString("name").equals("A!"), "客户端独立复用");
            run.calls.expect(0, 0, 0, 0);
        }
    }

    private static Path directory(Path root, String pack, String value) throws IOException {
        Path dir = Files.createDirectories(root.resolve("custom").resolve(pack));
        Files.writeString(dir.resolve("pack.json"), "{}");
        Files.writeString(dir.resolve("value.txt"), value);
        Files.writeString(Files.createDirectory(dir.resolve("items.v1")).resolve("main"), "1");
        return dir;
    }

    private static void archive(Path root, String prefix) throws IOException {
        try (var zip = new ZipOutputStream(Files.newOutputStream(root.resolve("custom/c.zip")))) {
            for (var file : Map.of("pack.json", "{}", "items.v1/main", "1", "value.txt", "C").entrySet()) {
                zip.putNextEntry(new ZipEntry(prefix + "/" + file.getKey()));
                zip.write(file.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
    }

    private static <T> T get(CompletableFuture<T> future) throws Exception { return future.get(10, TimeUnit.SECONDS); }
    private static void require(boolean test, String message) {
        if (!test) throw new AssertionError(message);
    }
}

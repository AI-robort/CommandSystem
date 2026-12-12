package org.blackhuhu.commandsystem.subsystem.database.control_pack;

import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackBaker;
import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackRegistry.RenderInfo;
import org.blackhuhu.commandsystem.api.database.control_pack.render.ControlPackRenderBaker;
import org.blackhuhu.commandsystem.api.database.control_pack.render.ControlPackRenderBaker.Format;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.PackState;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** 固定引用与热重载互相独立。业务测试使用纯字节成品，方块状态由真实客户端检查。 */
public final class RenderProductsCheck {
    private static final class Writer implements ControlPackRenderBaker {
        final AtomicInteger calls = new AtomicInteger();

        @Override public List<String> entries(ControlPackBaker.Input input) throws IOException {
            return input.files("items");
        }

        @Override public void bake(String entry, ControlPackBaker.Input input, OutputStream output) throws IOException {
            calls.incrementAndGet();
            byte[] bytes = input.readBytes(entry);
            output.write(bytes);
            if (bytes.length == 0) throw new IOException("模拟错误输入");
        }
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("pack-render-");
        try {
            check(root);
            System.out.println("RenderProductsCheck passed");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
    }

    private static void check(Path root) throws Exception {
        var codec = DataObjectTypeRegister.builtins().create();
        var server = new ControlPackRegistryImpl(Side.SERVER);
        var client = new ControlPackRegistryImpl(Side.CLIENT);
        var format = new RenderInfo(new Format("model", 1), "1.0", "test");
        var other = new RenderInfo(new Format("icon", 1), "1.0", "test");
        var writer = new Writer();
        server.registerRenderBaker(format, () -> writer);
        server.registerRenderBaker(other, Writer::new);
        client.registerRenderReader(format, () -> (asset, stream) -> new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        server.freeze();
        client.freeze();
        Path pack = Files.createDirectories(root.resolve("custom/test"));
        Files.writeString(pack.resolve("pack.json"), "{}");
        var items = Files.createDirectory(pack.resolve("items"));
        Path a = Files.writeString(items.resolve("a"), "original");
        Files.writeString(items.resolve("b"), "unrelated");
        var selected = new PackState("custom.test").capture(() -> true);
        try (var source = new ControlPackRuntime(root, () -> null, server, codec);
             var target = new ControlPackRuntime(root, () -> null, client, codec)) {
            var original = get(source.pin(selected, "model", "items/a"));
            var icon = get(source.pin(selected, "icon", "items/a"));
            require(original.asset().sha256().equals(icon.asset().sha256()) && !original.asset().equals(icon.asset()));
            reject(target.load(icon.asset(), icon.bytes()));
            var corrupt = original.bytes();
            corrupt[0] ^= 1;
            reject(target.load(original.asset(), corrupt));
            get(source.refresh());
            require(writer.calls.get() == 2);
            Files.writeString(a, "updated");
            get(source.refresh());
            var updated = get(source.pin(selected, "model", "items/a"));
            require(updated != original && writer.calls.get() == 3);
            require("updated".equals(get(target.load(updated.asset(), updated.bytes()))));
            Files.writeString(a, "");
            get(source.refresh());
            require(get(source.pin(selected, "model", "items/a")) == updated);
            Files.delete(a);
            get(source.refresh());
            reject(source.pin(selected, "model", "items/a"));
            require("original".equals(get(target.load(original.asset(), original.bytes()))));
        }
    }

    private static <T> T get(CompletableFuture<T> future) throws Exception { return future.get(10, TimeUnit.SECONDS); }

    private static void reject(CompletableFuture<?> future) throws Exception {
        try {
            get(future);
            throw new AssertionError("应拒绝无效引用");
        } catch (ExecutionException failure) {
            if (!(failure.getCause() instanceof IOException || failure.getCause() instanceof IllegalArgumentException)) throw failure;
        }
    }

    private static void require(boolean condition) {
        if (!condition) throw new AssertionError("外观版本、内容或依赖隔离错误");
    }
}

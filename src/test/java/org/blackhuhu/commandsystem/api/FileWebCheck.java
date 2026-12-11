package org.blackhuhu.commandsystem.api;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceProvider;
import net.neoforged.api.distmarker.Dist;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.file_web.FileWeb;
import org.blackhuhu.commandsystem.api.database.file_web.ImportWebNode;
import org.blackhuhu.commandsystem.api.database.file_web.RegisterWebNodeFactory;
import org.blackhuhu.commandsystem.api.database.file_web.WebNode;
import org.blackhuhu.commandsystem.api.database.file_web.WebNodeFactory;
import org.blackhuhu.commandsystem.api.database.file_web.detail_file.LuaFileDetail;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.auto_register.file_web.LuaFileNodeFactory;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.register_list.DatabaseMethodRegister;
import org.blackhuhu.commandsystem.register_list.WebNodeFactoryRegister;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.file_web.FileWebImpl;
import org.blackhuhu.commandsystem.subsystem.database.file_web.FileWebRuntime;
import org.blackhuhu.commandsystem.subsystem.database.server.ServerDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;

import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** 从真实的两个注册桥经数据库入口加载临时文件，覆盖磁盘事件、改边和回收。 */
public final class FileWebCheck {
    @Version("1") @RegisterWebNodeFactory(suffix = "txt")
    private static final class Text implements WebNodeFactory<String> {
        @Override public Class<String> type() { return String.class; }
        @Override public String parse(String path, byte[] bytes) { return new String(bytes, StandardCharsets.UTF_8); }
    }

    @Version("1") @RegisterWebNodeFactory(suffix = "bin")
    private static final class Binary implements WebNodeFactory<byte[]> {
        @Override public Class<byte[]> type() { return byte[].class; }
        @Override public byte[] parse(String path, byte[] bytes) { return bytes; }
    }

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("file-web-");
        try {
            var database = new DatabaseMethodRegister();
            var factories = new WebNodeFactoryRegister();
            AutoRegistry.scan(VersionRegistrationCheck.read(FileWebImpl.class, LuaFileNodeFactory.class, Text.class, Binary.class),
                    Dist.CLIENT, "test", Map.of(RegisterDatabase.class.getName(), database,
                            RegisterWebNodeFactory.class.getName(), factories));
            var empty = DataObjectTypeRegister.builtins().create().builder().build();
            WebNode<?> last;
            var disposed = new DirtyMarkTransfer();
            try (var server = new ServerDatabaseRegistryImpl(); var client = new DatabaseRegistryImpl()) {
                var pack = new HashMap<String, String>();
                var runtime = new FileWebRuntime(dir, () -> resources(pack), factories.create(Side.SERVER));
                server.attachFileWeb(runtime);
                client.attachFileWeb(new FileWebRuntime(dir, () -> ResourceProvider.EMPTY, factories.create(Side.CLIENT)));
                database.install(Side.SERVER, server);
                database.install(Side.CLIENT, client);
                server.init(empty);
                client.init(empty);
                UUID a = UUID.randomUUID(), b = UUID.randomUUID(), player = UUID.randomUUID();
                server.putAccount(a, empty.with("playerId", player).with("accountId", a));
                server.putAccount(b, empty.with("playerId", player).with("accountId", b));
                var account = server.storageByAccount(a).orElseThrow();
                FileWeb first = web(account);
                FileWeb second = web(server.storageByAccount(b).orElseThrow());
                check(first != second && first == web(server.storageByPlayer(player).orElseThrow()), "账号独立入口");
                sharing(dir, first, second, web(client), runtime);
                rollbackAndRecovery(dir, first, runtime);
                packageBoundary(dir, first);
                cycles(dir, first);
                leafAndConcurrency(dir, first, second);
                packages(dir, pack, runtime, first);
                last = second.retainRoot("main.lua");
                last.read(disposed);
                check(account.release(FileWeb.KEY) && web(account).getNode("main.lua").orElseThrow() == last,
                        "重建账号入口不能销毁共享图");
            }
            check(disposed.isDirty(), "关闭运行时应回收所有节点");
            expect(IllegalStateException.class, last::read);
            System.out.println("FileWebCheck passed: shared diamond, cycle, watch, rollback, recovery, isolation");
        } finally {
            try (var paths = Files.walk(dir)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
    }

    private static FileWeb web(DatabaseRegistry db) {
        return db.get(FileWeb.KEY, FileWeb.class).orElseThrow();
    }

    private static void sharing(Path dir, FileWeb first, FileWeb second, FileWeb client, FileWebRuntime runtime)
            throws Exception {
        Files.createDirectories(dir.resolve("lib"));
        String input = "import lib/a.lua as a\nimport 'lib/b.lua' as b\nreturn a + b";
        Files.writeString(dir.resolve("main.lua"), input);
        Files.writeString(dir.resolve("lib/a.lua"), "import ../common.lua as dep\nreturn dep");
        Files.writeString(dir.resolve("lib/b.lua"), "import .././common.lua as dep\nreturn dep");
        Path shared = Files.writeString(dir.resolve("common.lua"), "return 1");
        check(first.readText("main.lua").equals(input) && first.getNode("main.lua").isEmpty(), "原文读取不能建图");
        expect(IllegalArgumentException.class, () -> first.retainRoot("main.lua", String.class));
        var main = first.retainRoot("main.lua", LuaFileDetail.class);
        var same = second.retainRoot("./main.lua");
        var other = client.retainRoot("main.lua");
        check(main == same && other != main, "同服复用，双端隔离");
        var dirty = new DirtyMarkTransfer();
        var snapshot = ((ImportWebNode<LuaFileDetail>) main).read(dirty);
        check(List.copyOf(snapshot.children().keySet()).equals(List.of("lib/a.lua", "lib/b.lua")), "声明顺序");
        check(snapshot.data().imports().get("lib/a.lua").equals("a") && !snapshot.data().source().contains("import"),
                "清理源码并保留别名");
        var a = (ImportWebNode<?>) snapshot.children().get("lib/a.lua");
        var b = (ImportWebNode<?>) snapshot.children().get("lib/b.lua");
        var common = (ImportWebNode<?>) a.read().children().get("../common.lua");
        check(common == b.read().children().get(".././common.lua") && common.parents().size() == 2
                && common.read().children().isEmpty(), "菱形依赖只加载一个物理节点");
        var before = common.read();
        Files.writeString(shared, "return 2");
        await(runtime, dirty::isDirty);
        check(main.read() == snapshot && !common.read().stamp().same(before.stamp())
                && ((LuaFileDetail) before.data()).source().equals("return 1"), "子文件变化不改变父戳或旧快照");
        dirty.markClean();
        common.retryReload();
        check(!dirty.isDirty(), "重复事件不置脏");
        first.releaseRoot(main);
        check(second.getNode("main.lua").orElseThrow() == same, "第二个账号仍持有");
        var held = second.retainRoot("common.lua");
        Files.writeString(dir.resolve("main.lua"), "return 0");
        main.retryReload();
        check(dirty.markClean() && held.parents().isEmpty() && first.getNode(a.path()).isEmpty(), "换边并移除孤立节点");
        Files.writeString(shared, "return 3");
        common.retryReload();
        check(!dirty.isDirty(), "断开的依赖不再通知原根");
        second.releaseRoot(held);
        second.releaseRoot(same);
        check(dirty.markClean() && first.getNode("main.lua").isEmpty(), "回收最后入口并通知");
        expect(IllegalStateException.class, same::retryReload);
        client.releaseRoot(other);
    }

    private static void rollbackAndRecovery(Path dir, FileWeb web, FileWebRuntime runtime) throws Exception {
        Path entry = Files.writeString(dir.resolve("entry.lua"), "import middle.lua as middle");
        Files.writeString(dir.resolve("middle.lua"), "import missing.lua as missing");
        expect(IOException.class, () -> web.retainRoot("entry.lua"));
        check(web.getNode("entry.lua").isEmpty() && web.getNode("middle.lua").isEmpty(), "初次失败不应发布半张图");
        Files.writeString(entry, "return 0");
        var node = (ImportWebNode<?>) web.retainRoot("entry.lua");
        var dirty = new DirtyMarkTransfer();
        var old = node.read(dirty);
        Files.writeString(entry, "import middle.lua as middle");
        expect(IOException.class, node::retryReload);
        check(node.updateError().isPresent() && !dirty.isDirty() && node.read() == old
                && web.getNode("middle.lua").isEmpty(), "重载失败保留旧图和版本");
        runtime.tick();
        Files.writeString(dir.resolve("missing.lua"), "return 4");
        await(runtime, dirty::isDirty);
        check(node.updateError().isEmpty() && node.read().children().containsKey("middle.lua")
                && web.getNode("missing.lua").isPresent(), "补全缺失文件后自动恢复整条依赖");
        web.releaseRoot(node);
        var replacement = web.retainRoot("entry.lua");
        web.releaseRoot(node);
        check(replacement != node && web.getNode("entry.lua").orElseThrow() == replacement, "过期节点不能归还新入口");
        web.releaseRoot(replacement);
    }

    private static void cycles(Path dir, FileWeb web) throws Exception {
        Files.writeString(dir.resolve("x.lua"), "import y.lua as y");
        Files.writeString(dir.resolve("y.lua"), "import x.lua as x");
        var x = (ImportWebNode<?>) web.retainRoot("x.lua");
        var y = (ImportWebNode<?>) x.read().children().get("y.lua");
        check(y.read().children().get("x.lua") == x && web.collect() == 0, "循环内复用节点");
        web.releaseRoot(x);
        check(web.getNode("x.lua").isEmpty() && web.getNode("y.lua").isEmpty(), "无根环回收");
    }

    private static void packageBoundary(Path dir, FileWeb web) throws Exception {
        Path pack = Files.createDirectories(dir.resolve("custom/a"));
        Path other = Files.createDirectories(dir.resolve("custom/b"));
        Files.writeString(other.resolve("lib.lua"), "return 2");
        Path root = Files.writeString(pack.resolve("main.lua"), "return 1");
        var node = web.retainRoot("custom/a/main.lua");
        var before = node.read();
        Files.writeString(root, "import ../b/lib.lua as other");
        expect(SecurityException.class, node::retryReload);
        check(node.read() == before && node.updateError().orElseThrow() instanceof SecurityException
                && web.getNode("custom/b/lib.lua").isEmpty(), "跨包引用不能替换旧图");
        web.releaseRoot(node);
        expect(SecurityException.class, () -> web.retainRoot("custom/a/main.lua"));
        check(web.getNode("custom/a/main.lua").isEmpty(), "越界导入不能留下入口");
    }

    private static void leafAndConcurrency(Path dir, FileWeb first, FileWeb second) throws Exception {
        Files.write(dir.resolve("plain.bin"), new byte[]{1, 2});
        var bytes = first.retainRoot("plain.bin", byte[].class);
        bytes.read().data()[0] = 9;
        var original = second.getNode("plain.bin").orElseThrow().read();
        check(((byte[]) original.data())[0] == 1, "修改读取副本不能污染共享快照");
        bytes.retryReload();
        check(bytes.read() == original, "数组按内容判定变化");
        first.releaseRoot(bytes);
        Files.writeString(dir.resolve("plain.txt"), "hello");
        try (var threads = Executors.newFixedThreadPool(2)) {
            var left = threads.submit(() -> first.retainRoot("plain.txt", String.class));
            var right = threads.submit(() -> second.retainRoot("plain.txt"));
            var root = left.get();
            check(root == right.get() && !(root instanceof ImportWebNode<?>) && root.read().data().equals("hello"),
                    "并发首次持有同一叶子节点");
            first.releaseRoot(root);
            second.releaseRoot(right.get());
            check(first.getNode("plain.txt").isEmpty(), "每次持有必须配对释放");
        }
    }

    private static ResourceProvider resources(Map<String, String> pack) {
        return new ResourceProvider() {
            @Override public Optional<Resource> getResource(ResourceLocation id) { return Optional.empty(); }
            @Override public InputStream open(ResourceLocation id) throws IOException {
                String text = pack.get(id.toString());
                if (text == null) throw new FileNotFoundException(id.toString());
                return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
            }
        };
    }

    private static void packages(Path dir, Map<String, String> pack, FileWebRuntime runtime, FileWeb web)
            throws Exception {
        pack.put("demo:main.lua", "import dep.lua as dep");
        pack.put("demo:dep.lua", "return 5");
        var root = (ImportWebNode<?>) web.retainRoot("demo:main.lua");
        var dirty = new DirtyMarkTransfer();
        var dep = root.read(dirty).children().get("dep.lua");
        pack.put("demo:dep.lua", "return 6");
        runtime.reloadResources();
        check(dirty.markClean() && ((LuaFileDetail) dep.read().data()).source().equals("return 6"),
                "资源包替换后更新子节点并通知父节点");
        web.releaseRoot(root);
        Path archive = dir.resolve("demo.zip");
        writeZip(archive, "return 7");
        var zipped = (ImportWebNode<?>) web.retainRoot("demo.zip/main.lua");
        var updated = new DirtyMarkTransfer();
        var child = zipped.read(updated).children().get("dep.lua");
        check(child == web.getNode("zip:demo.zip!/dep.lua").orElseThrow(), "ZIP 路径共用身份");
        writeZip(archive, "return 8");
        await(runtime, updated::isDirty);
        check(((LuaFileDetail) child.read().data()).source().equals("return 8"), "ZIP 更新刷新内部依赖");
        web.releaseRoot(zipped);
    }

    private static void writeZip(Path file, String body) throws IOException {
        try (var zip = new ZipOutputStream(Files.newOutputStream(file))) {
            zip.putNextEntry(new ZipEntry("main.lua"));
            zip.write("import dep.lua as dep".getBytes(StandardCharsets.UTF_8));
            zip.putNextEntry(new ZipEntry("dep.lua"));
            zip.write(body.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void await(FileWebRuntime runtime, BooleanSupplier ready) throws InterruptedException {
        long deadline = System.nanoTime() + 5_000_000_000L;
        do {
            runtime.tick();
            if (ready.getAsBoolean()) return;
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("未收到磁盘变更");
    }

    @FunctionalInterface private interface Action { void run() throws Exception; }

    private static void expect(Class<? extends Exception> type, Action action) throws Exception {
        try {
            action.run();
        } catch (Exception failure) {
            if (type.isInstance(failure)) return;
            throw failure;
        }
        throw new AssertionError("应抛出 " + type.getSimpleName());
    }

    private static void check(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }
}

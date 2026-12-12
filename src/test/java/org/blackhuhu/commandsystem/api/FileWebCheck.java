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
import org.blackhuhu.commandsystem.api.util.version.Version;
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

    @Version("1") @RegisterWebNodeFactory(suffix = "list")
    private static final class Links implements WebNodeFactory.WithImports<String> {
        @Override public Class<String> type() { return String.class; }
        @Override public String parse(String path, byte[] bytes) { return new String(bytes, StandardCharsets.UTF_8); }
        @Override public List<String> imports(String data) {
            return data.lines().filter(line -> line.startsWith(">")).map(line -> line.substring(1)).toList();
        }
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
            AutoRegistry.scan(VersionRegistrationCheck.read(FileWebImpl.class, Links.class, Text.class, Binary.class),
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
                last = second.retainRoot("command_system:main.list");
                last.read(disposed);
                check(account.release(FileWeb.KEY) && web(account).getNode("command_system:main.list").orElseThrow() == last,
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
        String input = ">lib/a.list\n>lib/b.list";
        Files.writeString(dir.resolve("main.list"), input);
        Files.writeString(dir.resolve("lib/a.list"), ">../common.list");
        Files.writeString(dir.resolve("lib/b.list"), ">.././common.list");
        Path shared = Files.writeString(dir.resolve("common.list"), "1");
        check(first.readText("command_system:main.list").equals(input) && first.getNode("command_system:main.list").isEmpty(), "原文读取不能建图");
        expect(IllegalArgumentException.class, () -> first.retainRoot("command_system:main.list", byte[].class));
        var main = first.retainRoot("command_system:main.list", String.class);
        var same = second.retainRoot("command_system:./main.list");
        var other = client.retainRoot("command_system:main.list");
        check(main == same && other != main, "同服复用，双端隔离");
        var dirty = new DirtyMarkTransfer();
        var snapshot = ((ImportWebNode<String>) main).read(dirty);
        check(List.copyOf(snapshot.children().keySet()).equals(List.of("lib/a.list", "lib/b.list")), "声明顺序");
        check(snapshot.data().equals(input), "入口数据应与文件一致");
        var a = (ImportWebNode<?>) snapshot.children().get("lib/a.list");
        var b = (ImportWebNode<?>) snapshot.children().get("lib/b.list");
        var common = (ImportWebNode<?>) a.read().children().get("../common.list");
        check(common == b.read().children().get(".././common.list") && common.parents().size() == 2
                && common.read().children().isEmpty(), "菱形依赖只加载一个物理节点");
        var before = common.read();
        Files.writeString(shared, "2");
        await(runtime, dirty::isDirty);
        check(main.read() == snapshot && !common.read().stamp().same(before.stamp())
                && before.data().equals("1"), "子文件变化不改变父戳或旧快照");
        dirty.markClean();
        common.retryReload();
        check(!dirty.isDirty(), "重复事件不置脏");
        first.releaseRoot(main);
        check(second.getNode("command_system:main.list").orElseThrow() == same, "第二个账号仍持有");
        var held = second.retainRoot("command_system:common.list");
        Files.writeString(dir.resolve("main.list"), "0");
        main.retryReload();
        check(dirty.markClean() && held.parents().isEmpty() && first.getNode(a.path()).isEmpty(), "换边并移除孤立节点");
        Files.writeString(shared, "3");
        common.retryReload();
        check(!dirty.isDirty(), "断开的依赖不再通知原根");
        second.releaseRoot(held);
        second.releaseRoot(same);
        check(dirty.markClean() && first.getNode("command_system:main.list").isEmpty(), "回收最后入口并通知");
        expect(IllegalStateException.class, same::retryReload);
        client.releaseRoot(other);
    }

    private static void rollbackAndRecovery(Path dir, FileWeb web, FileWebRuntime runtime) throws Exception {
        Path entry = Files.writeString(dir.resolve("entry.list"), ">middle.list");
        Files.writeString(dir.resolve("middle.list"), ">missing.list");
        expect(IOException.class, () -> web.retainRoot("command_system:entry.list"));
        check(web.getNode("command_system:entry.list").isEmpty() && web.getNode("command_system:middle.list").isEmpty(), "初次失败不应发布半张图");
        Files.writeString(entry, "0");
        var node = (ImportWebNode<?>) web.retainRoot("command_system:entry.list");
        var dirty = new DirtyMarkTransfer();
        var old = node.read(dirty);
        Files.writeString(entry, ">middle.list");
        expect(IOException.class, node::retryReload);
        check(node.updateError().isPresent() && !dirty.isDirty() && node.read() == old
                && web.getNode("command_system:middle.list").isEmpty(), "重载失败保留旧图和版本");
        runtime.tick();
        Files.writeString(dir.resolve("missing.list"), "4");
        await(runtime, dirty::isDirty);
        check(node.updateError().isEmpty() && node.read().children().containsKey("middle.list")
                && web.getNode("command_system:missing.list").isPresent(), "补全缺失文件后自动恢复整条依赖");
        web.releaseRoot(node);
        var replacement = web.retainRoot("command_system:entry.list");
        web.releaseRoot(node);
        check(replacement != node && web.getNode("command_system:entry.list").orElseThrow() == replacement, "过期节点不能归还新入口");
        web.releaseRoot(replacement);
    }

    private static void cycles(Path dir, FileWeb web) throws Exception {
        Files.writeString(dir.resolve("x.list"), ">y.list");
        Files.writeString(dir.resolve("y.list"), ">x.list");
        var x = (ImportWebNode<?>) web.retainRoot("command_system:x.list");
        var y = (ImportWebNode<?>) x.read().children().get("y.list");
        check(y.read().children().get("x.list") == x && web.collect() == 0, "循环内复用节点");
        web.releaseRoot(x);
        check(web.getNode("command_system:x.list").isEmpty() && web.getNode("command_system:y.list").isEmpty(), "无根环回收");
    }

    private static void packageBoundary(Path dir, FileWeb web) throws Exception {
        Path pack = Files.createDirectories(dir.resolve("custom/a"));
        Path other = Files.createDirectories(dir.resolve("custom/b"));
        Files.writeString(other.resolve("lib.list"), "2");
        Path root = Files.writeString(pack.resolve("main.list"), "1");
        var node = web.retainRoot("command_system:custom/a/main.list");
        var before = node.read();
        Files.writeString(root, ">../b/lib.list");
        expect(SecurityException.class, node::retryReload);
        check(node.read() == before && node.updateError().orElseThrow() instanceof SecurityException
                && web.getNode("command_system:custom/b/lib.list").isEmpty(), "跨包引用不能替换旧图");
        web.releaseRoot(node);
        expect(SecurityException.class, () -> web.retainRoot("command_system:custom/a/main.list"));
        check(web.getNode("command_system:custom/a/main.list").isEmpty(), "越界导入不能留下入口");
    }

    private static void leafAndConcurrency(Path dir, FileWeb first, FileWeb second) throws Exception {
        Files.write(dir.resolve("plain.bin"), new byte[]{1, 2});
        var bytes = first.retainRoot("command_system:plain.bin", byte[].class);
        bytes.read().data()[0] = 9;
        var original = second.getNode("command_system:plain.bin").orElseThrow().read();
        check(((byte[]) original.data())[0] == 1, "修改读取副本不能污染共享快照");
        bytes.retryReload();
        check(bytes.read() == original, "数组按内容判定变化");
        first.releaseRoot(bytes);
        Files.writeString(dir.resolve("plain.txt"), "hello");
        try (var threads = Executors.newFixedThreadPool(2)) {
            var left = threads.submit(() -> first.retainRoot("command_system:plain.txt", String.class));
            var right = threads.submit(() -> second.retainRoot("command_system:plain.txt"));
            var root = left.get();
            check(root == right.get() && !(root instanceof ImportWebNode<?>) && root.read().data().equals("hello"),
                    "并发首次持有同一叶子节点");
            first.releaseRoot(root);
            second.releaseRoot(right.get());
            check(first.getNode("command_system:plain.txt").isEmpty(), "每次持有必须配对释放");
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
        pack.put("demo:main.list", ">dep.list");
        pack.put("demo:dep.list", "5");
        var root = (ImportWebNode<?>) web.retainRoot("command_system:demo:main.list");
        var dirty = new DirtyMarkTransfer();
        var dep = root.read(dirty).children().get("dep.list");
        pack.put("demo:dep.list", "6");
        runtime.reloadResources();
        check(dirty.markClean() && dep.read().data().equals("6"),
                "资源包替换后更新子节点并通知父节点");
        web.releaseRoot(root);
        Path archive = dir.resolve("demo.zip");
        writeZip(archive, "7");
        var zipped = (ImportWebNode<?>) web.retainRoot("command_system:demo.zip/main.list");
        var updated = new DirtyMarkTransfer();
        var child = zipped.read(updated).children().get("dep.list");
        check(child == web.getNode("command_system:zip:demo.zip!/dep.list").orElseThrow(), "ZIP 路径共用身份");
        writeZip(archive, "8");
        await(runtime, updated::isDirty);
        check(child.read().data().equals("8"), "ZIP 更新刷新内部依赖");
        web.releaseRoot(zipped);
    }

    private static void writeZip(Path file, String body) throws IOException {
        try (var zip = new ZipOutputStream(Files.newOutputStream(file))) {
            zip.putNextEntry(new ZipEntry("main.list"));
            zip.write(">dep.list".getBytes(StandardCharsets.UTF_8));
            zip.putNextEntry(new ZipEntry("dep.list"));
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

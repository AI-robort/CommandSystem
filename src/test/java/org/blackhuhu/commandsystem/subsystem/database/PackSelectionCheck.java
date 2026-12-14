package org.blackhuhu.commandsystem.subsystem.database;

import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.packs.resources.ResourceManager;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ServerControlPackCatalog.Registration;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.auto_register.control_pack.ControlPackImpl;
import org.blackhuhu.commandsystem.auto_register.file_web.CssFileNodeFactory;
import org.blackhuhu.commandsystem.auto_register.file_web.HtmlFileNodeFactory;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.database.client.ClientDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.file_source.PackIndex;
import org.blackhuhu.commandsystem.subsystem.database.server.DatabaseSession;
import org.blackhuhu.commandsystem.subsystem.database.server.ServerDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.util.file_web.FileWebRuntime;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;

/** 用真实编解码和独立目录检查未建号预览、清单权限、目录和 ZIP，客户端没有服务端文件根。 */
public final class PackSelectionCheck {
    private static final List<Registration> RULES = List.of(
            new Registration("pages", Side.CLIENT, true, List.of("page.txt", "b.txt", "ui/main.html")),
            new Registration("logic", Side.SERVER, true, List.of("page.txt", "b.txt", "private.txt")));
    private final UUID player = UUID.randomUUID();
    private final Queue<DataObject> inbound = new ConcurrentLinkedQueue<>();
    private final Queue<DataObject> outbound = new ConcurrentLinkedQueue<>();
    private final org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec codec = DataObjectTypeRegister.builtins().create();
    private final ServerDatabaseRegistryImpl server = new ServerDatabaseRegistryImpl();
    private final ClientDatabaseRegistryImpl client = new ClientDatabaseRegistryImpl(codec, outbound::add);
    private final DatabaseSession session = new DatabaseSession(server, player, codec, inbound::add);
    private int bodies;

    public static void main(String[] args) throws Exception {
        Path base = Files.createTempDirectory("control-pack-check-");
        try {
            var checks = new PackSelectionCheck();
            checks.verifyResources(base);
            checks.verify(base);
            PackEligibilityCheck.run(Files.createDirectory(base.resolve("qualification")));
        } finally {
            try (var files = Files.walk(base)) {
                for (var file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
            }
        }
    }

    private void pump() {
        for (DataObject data; (data = outbound.poll()) != null;) {
            if ("pack.read".equals(data.getString("op"))) bodies++;
            session.receive(codec.decode(codec.encode(data)));
        }
        session.tick();
        for (DataObject data; (data = inbound.poll()) != null;) client.receive(codec.decode(codec.encode(data)));
        client.tick();
    }

    private <T> T await(CompletionStage<T> stage) throws Exception {
        var future = stage.toCompletableFuture();
        long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (!future.isDone()) {
            if (System.nanoTime() > limit) throw new AssertionError("控制包请求超时");
            pump();
            Thread.sleep(2);
        }
        return future.join();
    }

    /** 同名资源包按命名空间隔离。展示目录中的冲突和伪造文件不能改变实际读取。 */
    private void verifyResources(Path base) throws Exception {
        Files.createDirectories(base.resolve("custom"));
        Path builtin = Files.createDirectories(base.resolve("builtin"));
        Path conflict = Files.createDirectories(builtin.resolve("alpha/demo")).resolve("pack.json");
        Files.writeString(conflict, "keep");
        for (String namespace : List.of("alpha", "beta")) {
            Path pack = Files.createDirectories(base.resolve("data/" + namespace + "/control_pack/packs/demo"));
            Files.writeString(pack.resolve("pack.json"), "{\"name\":\"" + namespace + "\"}");
            Files.writeString(Files.createDirectories(pack.resolve("client/ui")).resolve("main.html"), namespace);
            Files.writeString(Files.createDirectories(pack.resolve("server")).resolve("private.txt"), "secret");
            Files.writeString(Files.createDirectories(pack.resolve("preview")).resolve("card.html"), "detail");
        }
        var info = new PackLocationInfo("test", Component.literal("test"), PackSource.DEFAULT, Optional.empty());
        try (var resources = new MultiPackResourceManager(PackType.SERVER_DATA, List.of(new PathPackResources(info, base)))) {
            var index = PackIndex.scan(base, resources, codec, RULES);
            String key = "resource:beta:demo";
            check(index.selectable("resource:alpha:demo") && index.selectable(key));
            check(Files.readString(conflict).equals("keep"));
            Path copy = builtin.resolve("beta/demo");
            Path page = copy.resolve("client/ui/main.html");
            check(Files.readString(page).equals("beta"));
            check(Files.notExists(copy.resolve("preview")) && Files.notExists(copy.resolve("server")));
            Files.writeString(copy.resolve("pack.json"), "{}");
            Files.writeString(page, "fake");
            Files.writeString(page.resolveSibling("extra.html"), "extra");
            check(index.files(key, "client").equals(List.of("ui/main.html")));
            check(index.watch(key, "client", "ui/main.html") == null);
            check(new String(index.read(key, "client", "ui/main.html"), UTF_8).equals("beta"));
            Files.delete(page);
            check(new String(index.read(key, "client", "ui/main.html"), UTF_8).equals("beta"));
            Files.writeString(base.resolve("data/beta/control_pack/packs/demo/client/ui/main.html"), "updated");
            PackIndex.scan(base, resources, codec, RULES);
            check(Files.readString(page).equals("updated") && Files.readString(copy.resolve("pack.json")).contains("beta"));
            check(Files.readString(page.resolveSibling("extra.html")).equals("extra"));
        }
        System.out.println("Builtin mirror isolated across namespaces, edits, deletion and resource reload");
    }

    private void verify(Path base) throws Exception {
        try (server; client; session) {
            Path dir = Files.createDirectories(base.resolve("custom/测试 甲"));
            Files.writeString(dir.resolve("pack.json"), """
                    {"key":"fake","selectable":false,"any":{"a":42,"b":[true,null,"x"]}}
                    """);
            Files.writeString(Files.createDirectories(dir.resolve("server")).resolve("page.txt"), "private");
            Path content = Files.writeString(Files.createDirectories(dir.resolve("client")).resolve("page.txt"), "public");
            Files.writeString(Files.createDirectories(dir.resolve("preview")).resolve("theme.css"), "text { color: #fff; }");
            Files.writeString(dir.resolve("preview/test.html"), "<import path=\"theme.css\"/><template><text text=\"OK\"/></template>");
            Files.writeString(dir.resolve("preview/bad.html"), "<template><button onclick=\"x=1\"/></template>");
            Files.writeString(Files.createDirectories(dir.resolve("nested")).resolve("pack.json"), "{}");
            Files.writeString(Files.createDirectories(base.resolve("custom/broken")).resolve("pack.json"), "{");
            Files.writeString(Files.createDirectories(base.resolve("builtin/fake")).resolve("pack.json"), "{}");
            try (var zip = new ZipOutputStream(Files.newOutputStream(base.resolve("custom/B.zip")))) {
                zip.putNextEntry(new ZipEntry("outer/pack.json"));
                zip.write("{}".getBytes(UTF_8));
                zip.putNextEntry(new ZipEntry("outer/client/b.txt"));
                zip.write("zip".getBytes(UTF_8));
                zip.putNextEntry(new ZipEntry("outer/server/b.txt"));
                zip.write("private".getBytes(UTF_8));
            }
            var empty = codec.builder().build();
            for (var database : List.of(server, client)) {
                database.registerDatabaseMethod(ControlPack.KEY, () -> ControlPackImpl.class);
                database.init(empty);
            }
            client.attachFileWeb(new FileWebRuntime(suffix -> switch (suffix) {
                case "html" -> new HtmlFileNodeFactory(() -> null);
                case "css" -> new CssFileNodeFactory();
                default -> null;
            }));
            var index = PackIndex.scan(base, ResourceManager.Empty.INSTANCE, codec, RULES);
            server.installPacks(index);
            pump();
            String a = "custom:测试 甲";
            var entries = client.packs().snapshot(null).entries();
            check(entries.size() == 2 && entries.getLast().key().equals(a) && entries.getLast().selectable());
            check(entries.getLast().manifest().getInt("any.a") == 42 && entries.getLast().manifest().getList("any.b").get(1).isNull());
            check(bodies == 0 && client.accountTag() == null);
            session.receive(empty.with("op", "pack.select").with("epoch", 0L).with("request", 1L)
                    .with("catalog", index.catalog().revision()).with("packVersion", 0L).with("key", "custom:hidden"));
            pump();
            check(server.accountByPlayer(player).isEmpty());
            try (var preview = await(client.openPreview(a))) {
                check(bodies == 0 && server.accountByPlayer(player).isEmpty());
                var dirty = new DirtyMarkTransfer();
                var root = await(preview.files().retainRoot(preview.fileKey("test.html"), dirty));
                check(bodies == 2 && client.markCleanIfCurrent(dirty));
                preview.files().releaseRoot(root, dirty);
                try {
                    await(preview.files().retainRoot(preview.fileKey("bad.html"), new DirtyMarkTransfer()));
                    throw new AssertionError("预览接受脚本");
                } catch (CompletionException expected) {}
                try {
                    preview.fileKey("../server/page.txt");
                    throw new AssertionError("越过预览根");
                } catch (IllegalArgumentException expected) {}
            }
            check(server.accountByPlayer(player).isEmpty());
            await(client.packs().select(a));
            var account = client.accountTag();
            var view = server.forPlayer(player);
            var root = client.fileRoot(ControlPack.KEY);
            check(await(root.files()).equals(List.of("page.txt")));
            check(new String(await(view.readFile("controlPack:page.txt", null)).bytes(), UTF_8).equals("private"));
            var mark = new DirtyMarkTransfer();
            var bytes = await(client.readFile("controlPack:page.txt", mark));
            check(new String(bytes.bytes(), UTF_8).equals("public"));
            int count = bodies;
            check(bytes.identity() == await(client.readFile("controlPack:page.txt", mark)).identity() && bodies == count);
            var stamp = root.stamp();
            try (var preview = await(client.openPreview("custom:B"))) {
                check(preview.key().equals("custom:B") && root.stamp().same(stamp) && !mark.isDirty());
            }
            await(client.packs().select(a));
            check(root.stamp().same(stamp) && !mark.isDirty());
            Files.writeString(content, "new");
            for (int i=0; i<300 && !mark.isDirty(); i++) { pump(); Thread.sleep(5); }
            check(mark.isDirty());
            var edited = await(client.readFile("controlPack:page.txt", mark));
            check(new String(edited.bytes(), UTF_8).equals("new"));
            check(edited.identity() == bytes.identity() && !edited.stamp().same(bytes.stamp()));
            check(client.markCleanIfCurrent(mark));
            var replacement = Files.writeString(content.resolveSibling("replacement.txt"), "new");
            Files.move(replacement, content, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            for (int i = 0; i < 300 && !mark.isDirty(); i++) { pump(); Thread.sleep(5); }
            check(mark.isDirty());
            var replaced = await(client.readFile("controlPack:page.txt", mark));
            check(replaced.identity() != edited.identity() && !replaced.stamp().same(edited.stamp()));
            check(client.markCleanIfCurrent(mark));
            server.installPacks(PackIndex.scan(base, ResourceManager.Empty.INSTANCE, codec, RULES));
            pump();
            check(!root.stamp().same(stamp) && root.available());
            await(client.packs().select("custom:B"));
            check(account == client.accountTag() && await(root.files()).equals(List.of("b.txt")));
            check(new String(await(client.readFile("controlPack:b.txt", null)).bytes(), UTF_8).equals("zip"));
            System.out.println("PackSelectionCheck OK");
        }
    }

    private static void check(boolean condition) { if (!condition) throw new AssertionError(); }
}

package org.blackhuhu.commandsystem.api;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.subsystem.file_save.Config;
import org.blackhuhu.commandsystem.api.subsystem.file_save.ConfigWriter;
import org.blackhuhu.commandsystem.api.subsystem.file_save.RegisterFileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity.PlayerIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.ClientFixture;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.database.ServerFixture;
import org.blackhuhu.commandsystem.database.server.AccountSavedData;
import org.blackhuhu.commandsystem.subsystem.control_pack.PackIndex;
import org.blackhuhu.commandsystem.util.Side;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.stream.Stream;

import static org.blackhuhu.commandsystem.api.DatabaseCheck.*;

/** 资源就绪由测试触发。注册、账号、签发及按功能键读取使用正式入口。 */
final class BuildConfigCheck {
    private static final String UUID_PART = "c4ca2114-f707-41c2-96ad-32ecde15b586";
    private static final String DEFAULT = "commandsystem:defaults/build.json";
    private static final String BUILD = "control_pack/blue/build.json";
    private static final String PAGE = "control_pack/blue/ui/page.json";
    private static final AtomicInteger callbacks = new AtomicInteger();

    @RegisterFileModule(value = "extra", side = Side.SERVER) @Version("1.0")
    static class Old implements FileModule, Config {
        @Override public void create(ConfigWriter writer) { throw new AssertionError("落选 Config 被调用"); }
        @Override public void init(DataObject data) { throw new AssertionError("配置阶段触发了账号初始化"); }
        @Override public Optional<File> resolve(String path) { return Optional.empty(); }
        @Override public boolean release(String key) { return false; }
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
    }

    @RegisterFileModule(value = "extra", side = Side.SERVER) @Version("1.1")
    static final class Extra extends Old {
        static int constructed, initialized;
        static Extra configured;
        Extra() { constructed++; }
        @Override public void init(DataObject shared) { initialized++; }
        @Override public void create(ConfigWriter writer) {
            configured = this;
            check(writer.side() == Side.SERVER, "配置回调执行端错误");
            callbacks.incrementAndGet();
            writer.build("settings", ResourceLocation.parse("demo:extra/build.json"));
        }
    }

    @RegisterFileModule("read_only") @Version("1.0")
    static final class ReadOnly extends FileRegistryCheck.Local {
        ReadOnly() { throw new AssertionError("配置扫描构造了纯读取模块"); }
    }

    /** 手动注册与注解注册共用同一轮。回调对自己拿到的对象做改动不能污染其他模块。 */
    static final class Inspect extends Old {
        static ConfigWriter expired;
        @Override public void create(ConfigWriter writer) {
            expired = writer;
            writer.manifests("control_pack").get(ResourceLocation.parse("demo:" + BUILD))
                    .put("copyToLocal", false);
        }
    }

    private static final class Assets implements ResourceManager {
        final Map<ResourceLocation, Resource> items = new LinkedHashMap<>();
        final Map<String, AtomicInteger> reads = new LinkedHashMap<>();

        void put(String name, String value) {
            var counter = new AtomicInteger();
            reads.put(name, counter);
            items.put(ResourceLocation.parse(name), new Resource(null, () -> {
                counter.incrementAndGet();
                return new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8));
            }));
        }

        @Override public Optional<Resource> getResource(ResourceLocation id) {
            return Optional.ofNullable(items.get(id));
        }

        @Override public Map<ResourceLocation, Resource> listResources(String folder, Predicate<ResourceLocation> filter) {
            var matches = new LinkedHashMap<ResourceLocation, Resource>();
            items.forEach((id, resource) -> {
                if (id.getPath().startsWith(folder + "/") && filter.test(id)) matches.put(id, resource);
            });
            return matches;
        }

        @Override public List<Resource> getResourceStack(ResourceLocation id) { throw new AssertionError(); }
        @Override public Map<ResourceLocation, List<Resource>> listResourceStacks(String path, Predicate<ResourceLocation> filter) { throw new AssertionError(); }
        @Override public Set<String> getNamespaces() { throw new AssertionError(); }
        @Override public Stream<PackResources> listPacks() { throw new AssertionError(); }
    }

    private static String pack(String id, String options) {
        return """
                {"packinfo":{"id":"%s","uuid":"%s","version":"1.0"},
                 "server":{"gui":"ui/page.json"}%s}
                """.formatted(id, UUID_PART, options);
    }

    private static Assets assets() {
        var assets = new Assets();
        assets.put(DEFAULT, """
                {"directories":["empty/shared","../elsewhere","alias/elsewhere","also"],
                 "client":{"selector":"ui/gui.json"},
                 "copy":{"ui/gui.json":"resource:demo:selector.json","ui/page.html":"resource:demo:page.html",
                         "ui/data.bin":"resource:demo:binary","custom/intruder/build.json":"resource:demo:selector.json",
                         "../leak.json":"resource:demo:selector.json","C:/escape":"resource:demo:selector.json",
                         "alias/leak.json":"resource:demo:selector.json",
                         "bad/path.json":"resource:demo:../escape","missing.css":"resource:demo:nothing",
                         "retry.bin":"resource:demo:broken","still.css":"resource:demo:style"}}
                """);
        assets.put("demo:selector.json", "{\"title\":\"menu\"}");
        assets.put("demo:page.html", "<page>选择</page>\r\n");
        assets.put("demo:style", "body {}");
        assets.put("demo:extra/build.json", "{\"directories\":[\"server-only\"]}");
        assets.items.put(ResourceLocation.parse("demo:binary"),
                new Resource(null, () -> new ByteArrayInputStream(new byte[]{-1, 0, 1, -2})));
        assets.items.put(ResourceLocation.parse("demo:broken"), new Resource(null, () -> new InputStream() {
            int n;
            @Override public int read() throws IOException {
                if (++n > 3) throw new IOException("测试中断");
                return 123;
            }
        }));
        assets.put("demo:" + BUILD, pack("demo", """
                ,"copy":{"ui/page.json":"resource:demo:control_pack/blue/ui/page.json",
                         "../no.json":"resource:demo:selector.json","ui/page.html":"resource:demo:page.html"}
                """));
        assets.put("demo:" + PAGE, "{\"label\":\"demo\"}");
        assets.put("other:" + BUILD, pack("other", ",\"copyToLocal\":true"));
        assets.put("other:" + PAGE, "{\"label\":\"other\"}");
        assets.put("other:control_pack/blue/nested/build.json", pack("nested", ",\"copyToLocal\":false"));
        assets.put("other:control_pack/blue/nested/secret.txt", "nested");
        assets.put("conflict:" + BUILD, pack("conflict", ""));
        assets.put("conflict:" + PAGE, "{\"label\":\"conflict\"}");
        assets.put("remote:" + BUILD, pack("remote", ",\"copyToLocal\":false"));
        assets.put("remote:" + PAGE, "{\"label\":\"remote\"}");
        assets.put("broken:" + BUILD, "{");
        assets.put("invalid:" + BUILD, "{}");
        assets.put("invalid:control_pack/build.json", pack("bad", ""));
        assets.put("invalid:control_pack/wrong/build.json", pack("wrong", ",\"copyToLocal\":\"true\""));
        return assets;
    }

    private static void readPack(PlayerIdentity player, String id, String path, String label) throws Exception {
        var db = ServerAccountManager.getInstance();
        String key = id + "#" + UUID_PART;
        var selected = await(db.call(player, "control_pack", null).get("select", object("controlPackKey", key)));
        check(key.equals(text(selected, "controlPackKey")), "选包失败 " + id);
        var result = await(db.call(player, "control_pack", object("key", ":gui")).get("read", null));
        check(result.get("errorCode").isEmpty(), "读取失败 " + id + " " + result.values().keySet());
        check(path.equals(text(result, "path")), "控制包路径错误 " + text(result, "path"));
        check(label.equals(text(result.get("data").orElseThrow().toJava(DataObject.class), "label")), "包内容错误");
    }

    static void run(DataFileReader files) throws Exception {
        Path root = Files.createTempDirectory("build-check-").resolve("command_system");
        var assets = assets();
        Files.createDirectories(root.resolve("custom/manual"));
        FileRegistryCheck.linkOutside(root);
        Files.createDirectories(root.resolve("custom/conflict_blue"));
        Files.writeString(root.resolve("custom/conflict_blue/build.json"), pack("unrelated", ""));
        Files.writeString(root.resolve("custom/manual/build.json"), pack("manual",
                ",\"copy\":{\"ui/page.json\":\"resource:demo:control_pack/blue/ui/page.json\"}"));
        ServerFixture.start(new AccountSavedData(), root, files, null);
        try {
            var db = ServerAccountManager.getInstance();
            var table = db.getSystemAccount();
            check(table.fileRegistry().has("build") && !table.has("build", FileModule.class), "build 应挂在 root_file");
            table.fileRegistry().register("a_inspect", Inspect.class);
            int previous = Extra.constructed;
            int initCount = Extra.initialized;
            check(table.fileRegistry().has("extra") && Extra.constructed == previous, "查键不应触发懒加载");
            PackIndex.reload(table, assets);
            try {
                Inspect.expired.build("late", null);
                throw new AssertionError("回调结束后仍能写入");
            } catch (IllegalStateException expected) {}
            check(callbacks.get() == 1 && table.getInstance().isEmpty(), "未按端执行独立配置阶段");
            var configured = Extra.configured;
            check(configured != null && Extra.constructed == previous + 1 && Extra.initialized == initCount,
                    "配置只构造惰性对象，不能绑定账号或初始化读取阶段");
            check(Files.isDirectory(root.resolve("empty/shared")) && Files.isDirectory(root.resolve("also"))
                    && Files.isDirectory(root.resolve("settings/server-only")), "空目录、第三方配置");
            check(Files.readString(root.resolve("ui/page.html")).equals("<page>选择</page>\r\n")
                    && Arrays.equals(Files.readAllBytes(root.resolve("ui/data.bin")), new byte[]{-1, 0, 1, -2}), "原始字节");
            check(!Files.exists(root.resolve("custom/intruder")) && !Files.exists(root.resolveSibling("leak.json"))
                    && !Files.exists(root.resolve("custom/other_blue/nested"))
                    && !Files.exists(root.resolve("custom/other_blue+nested"))
                    && !Files.exists(root.resolve("custom/conflict_blue/ui"))
                    && !Files.exists(root.resolveSibling("external/leak.json"))
                    && !Files.exists(root.resolveSibling("external/elsewhere"))
                    && !Files.exists(root.resolveSibling("elsewhere")) && !Files.exists(root.resolve("custom/no.json"))
                    && !Files.exists(root.resolve("custom/remote_blue")) && !Files.exists(root.resolve("custom/invalid_blue"))
                    && !Files.exists(root.resolve("custom/invalid_wrong")) && !Files.exists(root.resolve("retry.bin"))
                    && !Files.exists(root.resolve("missing.css")) && Files.exists(root.resolve("still.css")), "越界或失败隔离");
            try (var paths = Files.walk(root)) {
                check(paths.noneMatch(p -> p.toString().endsWith(".tmp")), "写盘失败残留临时文件");
            }
            var id = UUID.randomUUID();
            PlayerIdentity player = () -> id;
            check(db.createAccount(player), "账号创建");
            var rootStorage = await(table.getDataStorage("root_file"));
            check(rootStorage.has("build", FileModule.class, Config.class)
                    && rootStorage.has("control_pack", FileModule.class, Config.class)
                    && !rootStorage.has("read_only", FileModule.class, Config.class), "Config 类型匹配");
            var playerTable = db.getDataTable(db.getAccountUuid(player));
            var one = table.bridges("root_file", DataStorage.class).child("extra", Extra.class)
                    .wrap((module, node, data) -> CompletableFuture.completedFuture(data), () -> true);
            var two = playerTable.bridges("root_file", DataStorage.class).child("extra", Extra.class)
                    .wrap((module, node, data) -> CompletableFuture.completedFuture(data), () -> true);
            await(CompletableFuture.allOf(one.prepare().toCompletableFuture(), two.prepare().toCompletableFuture()));
            check(table.getInstance().contains(configured) && playerTable.getInstance().contains(configured)
                    && Extra.initialized == initCount + 1, "配置与不同账号读取应复用唯一实例");
            var rootFile = db.call(player, "root_file", object("request", "ui/gui.json"));
            check(text(await(rootFile.get("read", null)), "title").equals("menu"), "根清单默认内容");
            readPack(player, "demo", "control_pack:demo_blue/ui/page.json", "demo");
            readPack(player, "other", "control_pack:other_blue/ui/page.json", "other");
            readPack(player, "manual", "control_pack:manual/ui/page.json", "demo");
            readPack(player, "remote", "resource:remote:control_pack/blue/ui/page.json", "remote");
            readPack(player, "conflict", "resource:conflict:control_pack/blue/ui/page.json", "conflict");
            check(assets.reads.get("demo:" + BUILD).get() == 1 && callbacks.get() == 1, "重复配置或读取资源清单");
            Path page = root.resolve("custom/demo_blue/ui/page.json");
            Files.writeString(page, "{\"label\":\"edited\"}");
            Files.delete(root.resolve("custom/demo_blue/ui/page.html"));
            Files.writeString(root.resolve("ui/gui.json"), "{\"title\":\"edited\"}");
            Files.writeString(root.resolve("build.json"), """
                    {"copy":{"ui/gui.json":"resource:demo:selector.json","moved/page.html":"resource:demo:page.html",
                            "retry.bin":"resource:demo:broken"}}
                    """);
            assets.put("demo:broken", "recovered");
            PackIndex.reload(table, assets);
            check(Extra.configured == configured && Extra.constructed == previous + 1, "配置重载重复构造模块");
            check(callbacks.get() == 2 && assets.reads.get(DEFAULT).get() == 1
                    && assets.reads.get("demo:selector.json").get() == 1, "重载打开了已有目标的源资源");
            check(Files.readString(root.resolve("retry.bin")).equals("recovered")
                    && Files.exists(root.resolve("moved/page.html")) && Files.exists(root.resolve("ui/page.html"))
                    && Files.exists(root.resolve("custom/demo_blue/ui/page.html")), "改清单、补缺和重试");
            check(text(await(rootFile.get("read", null)), "title").equals("edited"), "覆盖了根目录编辑");
            readPack(player, "demo", "control_pack:demo_blue/ui/page.json", "edited");
            assets.put("demo:" + BUILD, pack("demo", ",\"copyToLocal\":false"));
            Files.delete(root.resolve("custom/demo_blue/ui/page.html"));
            Files.writeString(root.resolve("build.json"), "{");
            PackIndex.reload(table, assets);
            check(!Files.exists(root.resolve("custom/demo_blue/ui/page.html")) && Files.readString(page).contains("edited")
                    && Files.readString(root.resolve("build.json")).equals("{"), "关闭复制后改动了已有包或损坏清单");
            readPack(player, "demo", "control_pack:demo_blue/ui/page.json", "edited");
        } finally {
            ServerFixture.stop();
        }
        simultaneous(files);
        System.out.println("BuildConfigCheck passed: Config selection, defaults, opt-out, addons, raw copy, preservation, reload, containment, concurrency");
    }

    private static void simultaneous(DataFileReader files) throws Exception {
        Path root = Files.createTempDirectory("build-race-").resolve("command_system");
        var a = new Assets();
        var b = new Assets();
        String manifest = "{\"copy\":{\"shared.json\":\"resource:test:shared.json\"}}";
        a.put(DEFAULT, manifest);
        b.put(DEFAULT, manifest);
        a.put("test:shared.json", "{\"origin\":\"client\"}");
        b.put("test:shared.json", "{\"origin\":\"server\"}");
        b.put("demo:extra/build.json", "{}");
        ClientFixture.start(root, files);
        ServerFixture.start(new AccountSavedData(), root, files, null);
        try {
            var client = ClientManager.getInstance();
            var server = ServerAccountManager.getInstance();
            var first = CompletableFuture.runAsync(() -> PackIndex.reload(client.getSystemAccount(), a));
            var second = CompletableFuture.runAsync(() -> PackIndex.reload(server.getSystemAccount(), b));
            await(CompletableFuture.allOf(first, second));
            var result = await(client.call("root_file", object("request", "shared.json")).get("read", null));
            check(Set.of("client", "server").contains(text(result, "origin")), "并发写入结果不完整");
            check(!client.getSystemAccount().fileRegistry().has("extra") && callbacks.get() == 4, "分端配置回调次数");

            // 内置服务端与客户端共用磁盘，但资源包可能只在各自清单中提供本端分区。
            a.put("split:" + BUILD, pack("split", "").replace("\"server\"", "\"client\""));
            a.put("split:" + PAGE, "{\"label\":\"local-client\"}");
            b.put("split:" + BUILD, pack("split", ""));
            b.put("split:" + PAGE, "{\"label\":\"server-data\"}");
            PackIndex.reload(client.getSystemAccount(), a);
            PackIndex.reload(server.getSystemAccount(), b);
            UUID playerId = UUID.randomUUID();
            PlayerIdentity player = () -> playerId;
            check(server.createAccount(player), "创建单人游戏账号");
            readPack(player, "split", "resource:split:control_pack/blue/ui/page.json", "server-data");
            check(Files.readString(root.resolve("custom/split_blue/ui/page.json")).contains("local-client"),
                    "服务端覆盖了客户端生成的同名文件");
            Files.writeString(root.resolve("custom/split_blue/build.json"),
                    pack("split", "").replace("\"gui\":\"ui/page.json\"", ""));
            PackIndex.reload(server.getSystemAccount(), b);
            check("FEATURE_NOT_FOUND".equals(code(await(server.call(player, "control_pack", object("key", "gui"))
                    .get("read", null)))), "资源清单不应重新启用用户从本地分区删除的键");
        } finally {
            ClientFixture.stop();
            ServerFixture.stop();
        }
    }
}

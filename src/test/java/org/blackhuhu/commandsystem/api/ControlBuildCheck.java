package org.blackhuhu.commandsystem.api;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.file.FileWebParser;
import org.blackhuhu.commandsystem.api.subsystem.file_web.RegisterFileWebParser;
import org.blackhuhu.commandsystem.api.subsystem.html.file.FileRoot;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebImport;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.database.file.CommandSystemFiles;
import org.blackhuhu.commandsystem.database.file.DefaultBuild;
import org.blackhuhu.commandsystem.database.file_web.FileWebStorage;
import org.blackhuhu.commandsystem.database.registry.DefaultFiles;
import org.blackhuhu.commandsystem.database.server.WorldAccounts;
import org.blackhuhu.commandsystem.event.TestFileServices;
import org.blackhuhu.commandsystem.subsystem.control_pack.ControlPack;
import org.blackhuhu.commandsystem.subsystem.control_pack.ControlPackHandle;
import org.blackhuhu.commandsystem.subsystem.control_pack.GetControlBuildHandle;
import org.blackhuhu.commandsystem.subsystem.file_reader_write.JsonFileReader;
import org.blackhuhu.commandsystem.subsystem.file_reader_write.TextFileReader;
import org.blackhuhu.commandsystem.subsystem.file_web.CssWebParser;
import org.blackhuhu.commandsystem.subsystem.file_web.HtmlWebParser;
import org.blackhuhu.commandsystem.subsystem.file_web.JsonWebParser;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.data_object.codec.SnapshotCodec;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

/** 只提供启动前的旧存档、资源和目录。所有玩家查询与失效检查均通过注册句柄。 */
public final class ControlBuildCheck {
    private static final String NAME = "get_control_build";
    private static final UUID ALPHA = UUID.randomUUID(), BETA = UUID.randomUUID(), EMPTY = UUID.randomUUID();
    private static final UUID PAIR = UUID.randomUUID(), PEER = UUID.randomUUID();
    private static final String ID = "demo:group";
    private static final String UUID_A = "1739b289-85c6-45b7-9c67-b2b047924cf6";
    private static final String UUID_B = "4b72b1a9-86bc-47da-bef2-36a12a9631dc";
    private static final String PACK = "example:control_pack/blue/";
    private static final String MAIN = "{\"title\":\"%s\",\"import\":{\"page\":\"pages/main.html\"}}";
    private static final CompletableFuture<Void> started = new CompletableFuture<>(), resume = new CompletableFuture<>();
    private static final CompletableFuture<Void> held = new CompletableFuture<>(), release = new CompletableFuture<>();

    /** 仅计量临时目录中清单的物理读取次数，解析仍走正式 JSON 读取器。 */
    private static final class Reads implements DataFileReader.ResourceReader {
        private final JsonFileReader delegate = new JsonFileReader();
        private final Map<Path, Integer> manifests = new ConcurrentHashMap<>();

        @Override public DataObject read(Path path) throws IOException {
            if (path.getFileName().toString().equals("build.json")) manifests.merge(path, 1, Integer::sum);
            return delegate.read(path);
        }

        @Override public DataObject readResource(byte[] bytes) throws IOException {
            return delegate.readResource(bytes);
        }

        Map<Path, Integer> snapshot() { return Map.copyOf(manifests); }
    }

    @Version("1") @RegisterFileWebParser("gate")
    public static final class Gate implements FileWebParser {
        @Override public List<Import> parse(DataObject file) {
            if ("slow".equals(text(file, "content"))) {
                started.complete(null);
                resume.orTimeout(15, TimeUnit.SECONDS).join();
            } else if ("stable".equals(text(file, "content"))) {
                held.complete(null);
                release.orTimeout(15, TimeUnit.SECONDS).join();
            }
            return List.of();
        }
    }

    private static DataObject data(Map<String, ?> fields) {
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(fields);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static WorldAccounts fixture() {
        var root = new CompoundTag();
        root.putUUID("system", UUID.randomUUID());
        var players = new CompoundTag();
        var accounts = new ListTag();
        for (UUID player : List.of(ALPHA, BETA, PAIR, EMPTY, PEER)) {
            var id = UUID.randomUUID();
            players.putUUID(player.toString(), id);
            var owner = new CompoundTag();
            owner.putUUID("id", id);
            if (!player.equals(EMPTY)) {
                var path = new ListTag();
                path.add(StringTag.valueOf("root_file"));
                path.add(StringTag.valueOf("control_pack"));
                var saved = new CompoundTag();
                saved.put("path", path);
                var key = player.equals(PAIR) ? "pair:group#" + UUID_A : ID + "#" + (player.equals(BETA) ? UUID_B : UUID_A);
                saved.putByteArray("data", SnapshotCodec.encode(data(Map.of("controlPackKey", key))));
                var records = new ListTag();
                records.add(saved);
                owner.put("storage", records);
            }
            accounts.add(owner);
        }
        root.put("players", players);
        root.put("accounts", accounts);
        return WorldAccounts.read(root, null);
    }

    private static String manifest(String uuid, String version, String relative) {
        return """
                {"packinfo":{"id":"%s","uuid":"%s","version":"%s"},"copyToLocal":false,
                  "client":{"client_only":"private.json"},
                  "server":{"gui":"%s","plain":"readme.note","bad":"../escape.json","missing":"absent.json",
                            "cross":"cross.json","nested":"sub/child.json","no_reader":"unknown.missing",
                            "link":"alias/leak.json","delay":"slow.gate","stable":"stable.gate"}}
                """.formatted(ID, uuid, version, relative);
    }

    private static DataHandle issue(UUID player, String key) {
        var handle = ServerAccountManager.getInstance().call((CallIdentity.PlayerIdentity) () -> player, NAME,
                key == null ? null : data(Map.of("key", key)));
        check(handle.getBridges().keySet().equals(Set.of("read")), "控制包只应签发 read");
        return handle;
    }

    private static DataObject read(DataHandle handle) {
        return handle.get("read", null).toCompletableFuture().orTimeout(8, TimeUnit.SECONDS).join();
    }

    private static DataObject query(DataHandle handle, String operation, DataObject input) {
        return handle.get(operation, input).toCompletableFuture().orTimeout(8, TimeUnit.SECONDS).join();
    }

    private static DataObject inspect(DataHandle handle, String key) {
        return query(handle, "detail", data(Map.of("key", key)));
    }

    private static boolean dirty(DataHandle handle, String operation) {
        return handle.getBridges().get(operation).getDirtyMark().getAsBoolean();
    }

    private static boolean dirty(DataHandle handle) {
        return handle.getBridges().get("read").getDirtyMark().getAsBoolean();
    }

    private static void waitDirty(DataHandle handle) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (!dirty(handle)) {
            check(System.nanoTime() < deadline, "没有收到清单或内容变更");
            Thread.sleep(20);
        }
    }

    private static String text(DataObject data, String key) {
        return data.get(key).orElseThrow(() -> new AssertionError("缺少 " + key + "，收到 " + data.values().keySet()))
                .toJava(String.class);
    }

    private static void error(DataHandle handle, String expected) {
        var reply = read(handle);
        check(expected.equals(text(reply, "errorCode")), "预期 " + expected + " 实际 " + text(reply, "errorCode"));
    }

    private static FileWebImport page(DataHandle handle, String title) {
        var answer = read(handle);
        check(answer.get("errorCode").isEmpty(), "文件网读取错误 " + answer.get("errorCode").map(v -> v.toJava(String.class)));
        var node = answer.get("root").orElseThrow().toJava(FileWebImport.class);
        check(text(node.data(), "title").equals(title), "包来源不符 " + title);
        return node;
    }

    private static void local(Path folder, String name, String text) throws IOException {
        Path path = folder.resolve(name);
        Files.createDirectories(path.getParent());
        Files.writeString(path, text);
    }

    public static void main(String[] args) throws Exception {
        var rules = RegistryScan.rules();
        RegistryScan.scan(VersionRegistrationCheck.read(JsonFileReader.class, TextFileReader.Html.class, TextFileReader.Css.class,
                DefaultBuild.class, DefaultBuild.ResourceHandle.class, CommandSystemFiles.class, CommandSystemFiles.Handle.class,
                ControlPack.class, ControlPackHandle.class, GetControlBuildHandle.class, FileWebStorage.class, FileWebStorage.Handle.class,
                JsonWebParser.class, HtmlWebParser.class, CssWebParser.class, Gate.class), Dist.CLIENT, "pack-check", rules);
        RegistryScan.registerMembers(rules, Dist.CLIENT);
        var services = new TestFileServices();
        ServerAccountManager.Lifecycle.start(null, fixture(), ignored -> {});
        ClientManager.Lifecycle.start();
        try {
            verify(Files.createTempDirectory("control-build-check-"));
            ServerAccountManager.Lifecycle.stop();
            selections(Files.createTempDirectory("control-account-check-"));
        } finally {
            ClientManager.Lifecycle.stop();
            ServerAccountManager.Lifecycle.stop();
            services.close();
        }
        System.out.println("ControlBuildCheck passed: versions, graph, dirty reload, fresh accounts, co-control, world limit and save/reopen");
    }

    private static DataHandle selector(UUID player) {
        return ServerAccountManager.getInstance().call((CallIdentity.PlayerIdentity) () -> player, "control_pack", null);
    }

    private static DataObject confirm(DataHandle handle, String key) {
        return query(handle, "select", data(Map.of("key", key)));
    }

    private static void start(WorldAccounts world, Path config) {
        ServerAccountManager.Lifecycle.start(null, world, ignored -> {}, () -> 4);
        var assets = new DefaultFileCheck.Assets();
        assets.put("commandsystem:defaults/build.json", "{\"server\":{},\"client\":{}}");
        DefaultFiles.prepare(ServerAccountManager.getInstance().getRegistry(), Side.SERVER, config,
                DefaultFileCheck.readers(Side.SERVER), assets);
    }

    /** 世界装配和关服使用正式 NBT。玩家业务只经签发的句柄，离线检查只看绑定和回收顺序。 */
    private static void selections(Path config) throws Exception {
        var custom = config.resolve("command_system/custom");
        for (String uuid : List.of(UUID_A, UUID_B)) {
            var dir = custom.resolve(uuid);
            local(dir, "build.json", """
                    {"packinfo":{"id":"fleet","uuid":"%s","version":"1"},
                    "client":{"gui":"menu.json"},"server":{"rules":"rules.json"}}
                    """.formatted(uuid));
            local(dir, "rules.json", "{}");
        }
        String a = "fleet#" + UUID_A, b = "fleet#" + UUID_B;
        var world = new WorldAccounts();
        start(world, config);
        var guest = selector(ALPHA);
        var forged = data(Map.of("key", a, "account", BETA, "player", BETA));
        check("INVALID_INPUT".equals(text(query(guest, "select", forged), "errorCode"))
                && "PACK_NOT_FOUND".equals(text(confirm(guest, "other#" + UUID_A), "errorCode"))
                && query(guest, "current", null).values().isEmpty(), "伪造参数或未授权选择建号");
        check(!ClientManager.getInstance().call("control_pack", null).getBridges().containsKey("select")
                && !ServerAccountManager.getInstance().call(new CallIdentity.SystemIdentity() {},
                "control_pack", null).getBridges().containsKey("select"), "客户端本地或系统账号获得建号权限");
        var first = confirm(guest, a);
        check(first.values().size() == 1 && a.equals(text(first, "controlPackKey"))
                && dirty(guest, "current") && "REAPPLY".equals(text(confirm(guest, b), "errorCode")), "首次建号回执或撤权失败");
        ServerAccountManager.Lifecycle.stop();
        var saved = world.save(new CompoundTag(), null);
        var players = saved.getCompound("players");
        var shared = players.getUUID(ALPHA.toString());
        // 预置一份两个玩家控制同一账号的世界，第二个玩家离线时也必须保护这份绑定。
        players.putUUID(BETA.toString(), shared);
        world = WorldAccounts.read(saved, null);
        start(world, config);
        var peer = selector(BETA);
        check(a.equals(text(query(peer, "current", null), "controlPackKey")), "共控玩家未恢复原包");
        var previous = issue(ALPHA, null);
        check("rules.json".equals(text(read(previous), "rules")), "服务端分区未恢复");
        check(b.equals(text(confirm(selector(ALPHA), b), "controlPackKey")), "切换控制包失败");
        var oldest = world.save(new CompoundTag(), null).getCompound("players").getUUID(ALPHA.toString());
        error(previous, "REAPPLY");
        check(!dirty(peer, "current") && a.equals(text(query(peer, "current", null), "controlPackKey")),
                "换包修改了原账号或撤销了其他控制者");
        ServerAccountManager.Lifecycle.disconnect(BETA);
        check(a.equals(text(confirm(selector(ALPHA), a), "controlPackKey")), "切回同包失败");
        check(a.equals(text(confirm(selector(ALPHA), a), "controlPackKey")), "显式同包建号失败");
        ServerAccountManager.Lifecycle.stop();
        world = WorldAccounts.read(world.save(new CompoundTag(), null), null);
        var order = world.last().uncontrolled();
        check(order.size() == 2 && order.getFirst().equals(oldest)
                && !order.contains(shared) && !order.contains(world.last().bindings().get(ALPHA)),
                "同包复用了账号、离线失去控制或释放顺序未保存");
        start(world, config);
        var racing = selector(EMPTY);
        var one = racing.get("select", data(Map.of("key", a))).toCompletableFuture();
        var two = racing.get("select", data(Map.of("key", b))).toCompletableFuture();
        var results = List.of(one.get(8, TimeUnit.SECONDS), two.get(8, TimeUnit.SECONDS));
        check(results.stream().filter(r -> r.get("controlPackKey").isPresent()).count() == 1
                && results.stream().anyMatch(r -> r.get("errorCode").isPresent() && "REAPPLY".equals(text(r, "errorCode"))),
                "同一次授权并发创建了两个账号");
        ServerAccountManager.Lifecycle.stop();
        world = WorldAccounts.read(world.save(new CompoundTag(), null), null);
        check(world.last().uncontrolled().equals(List.of(order.getLast()))
                && shared.equals(world.last().bindings().get(BETA)), "没有按保存的顺序回收最早无人控制的账号");
        start(world, config);
        check(b.equals(text(confirm(selector(PAIR), b), "controlPackKey")), "没有回收最后一个空闲账号");
        var existing = selector(ALPHA);
        check("ACCOUNT_LIMIT".equals(text(confirm(existing, b), "errorCode"))
                && "ACCOUNT_LIMIT".equals(text(confirm(selector(PEER), b), "errorCode"))
                && a.equals(text(query(existing, "current", null), "controlPackKey"))
                && a.equals(text(query(selector(BETA), "current", null), "controlPackKey")),
                "满额时错误回收了受控账号或修改了原绑定");
    }

    private static void verify(Path config) throws Exception {
        var client = ClientManager.getInstance();
        var server = ServerAccountManager.getInstance();
        var assets = new DefaultFileCheck.Assets();
        var files = DefaultFileCheck.readers(Side.SERVER);
        var disk = new Reads();
        files.registerReader("json", disk);
        files.registerReader("note", new TextFileReader() {});
        files.registerReader("gate", new TextFileReader() {});
        assets.put("commandsystem:defaults/build.json", "{\"server\":{},\"client\":{}}");
        // 服务端从同一个 assets 清单取 server 分区，内容仍必须在本端 data 中查找。
        assets.put(PACK + "build.json", manifest(UUID_A, "999", "obsolete.json"));
        assets.putClient(PACK + "build.json", manifest(UUID_A, "1.10", "ui/main.json")
                .replace("\"packinfo\":{", "\"packinfo\":{\"name\":\"示例包\",\"author\":\"作者\","
                        + "\"description\":\"资源详情\",\"secret\":\"private\","));
        assets.putClient(PACK + "ui/main.json", MAIN.formatted("client"));
        assets.put(PACK + "ui/main.json", MAIN.formatted("resource"));
        assets.put(PACK + "ui/pages/main.html", "<import path='../style.css'/><text text='resource'/>");
        assets.put(PACK + "ui/style.css", "text { color: blue; }");
        assets.put(PACK + "readme.note", "resource note");
        assets.put(PACK + "unknown.missing", "present but unsupported");
        assets.put(PACK + "cross.json", "{\"import\":\"../blue/ui/main.json\"}");
        assets.putClient(PACK + "sub/build.json", manifest(UUID_B, "0.1", "child.json"));
        assets.put(PACK + "sub/child.json", "{}");
        var custom = config.resolve("command_system/custom");
        var local = custom.resolve("manual");
        local(local, "build.json", manifest(UUID_A, "1.9", "other/main.json"));
        local(local, "other/main.json", MAIN.formatted("local"));
        local(local, "other/pages/main.html", "<import path='../style.css'/><text text='local'/>");
        local(local, "other/style.css", "text { color: green; }");
        local(local, "readme.note", "local note");
        local(local, "slow.gate", "slow");
        local(local, "stable.gate", "stable");
        local(local, "new.gate", "fast");
        local(local, "cross.json", "{\"import\":\"../manual/other/main.json\"}");
        local(local, "sub/build.json", manifest(UUID_B, "1000", "child.json"));
        local(local, "sub/child.json", "{}");
        local(custom, "invalid/build.json", "{");
        local(custom, "incomplete/build.json", manifest("1-2-3-4-5", "5.0", "other.json"));
        local(custom, "second/build.json", manifest(UUID_B, "1.0", "other/main.json"));
        local(custom, "second/other/main.json", MAIN.formatted("beta"));
        local(custom, "second/other/pages/main.html", "<text text='second'/>");
        String pair = manifest(UUID_A, "1.0", "feature.note").replace(ID, "pair:group");
        assets.put("pair:control_pack/demo/build.json", pair);
        assets.put("pair:control_pack/demo/feature.note", "paired resource");
        assets.put("example:control_pack/hidden/build.json",
                manifest(UUID_B, "1", "secret.json").replace(ID, "hidden")
                        .replace("\"client\":{\"client_only\":\"private.json\"},", ""));
        String pairedLocal = """
                {"packinfo":{"id":"pair:group","uuid":"%s","version":"1.0.0"},"client":{"gui":"ui.json"}}
                """.formatted(UUID_A);
        local(custom, "pair_demo/build.json", pairedLocal);
        DefaultFileCheck.linkOutside(local);
        local(custom, "outside/leak.json", "{}");
        DefaultFiles.prepare(server.getRegistry(), Side.SERVER, config, files, assets);
        check(assets.reads(PACK + "build.json") == 1 && assets.reads(PACK + "ui/main.json") == 0,
                "清单被重复扫描或提前读取业务文件");
        check(!Files.exists(custom.resolve("example_blue")), "禁止复制的模板仍然写盘");
        check(client.fileRegistry().has("control_pack") && server.fileRegistry().has("control_pack"), "两端文件注册失败");
        var guestId = UUID.randomUUID();
        CallIdentity.PlayerIdentity guest = () -> guestId;
        var directory = server.call(guest, "control_pack", null);
        check(directory.getBridges().keySet().equals(Set.of("list", "detail", "current", "select", "client")), "选择器权限与声明不符");
        check(server.call(guest, "control_pack", data(Map.of("key", ID))).getBridges().isEmpty(), "允许伪造申请");
        check(ServerAccountManager.Lifecycle.remote(guestId).getHandle("control_pack", null)
                .getBridges().keySet().equals(directory.getBridges().keySet()), "真实连接缺少查询权限");
        var selected = server.call((CallIdentity.PlayerIdentity) () -> ALPHA, "control_pack", null);
        String keyA = ID + "#" + UUID_A, keyB = ID + "#" + UUID_B;
        var listing = query(directory, "list", null);
        var rows = listing.get("packs").orElseThrow().toJava(List.class);
        check(rows.size() == 3 && SnapshotCodec.encode(listing) != null, "出现重复、服务端专属或无法传输的包");
        var keys = new java.util.HashSet<String>();
        for (var row : rows) {
            var item = ((org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer) row)
                    .toJava(DataObject.class);
            check(item.values().keySet().equals(Set.of("key", "id", "uuid", "version", "name", "author", "selectable")),
                    "列表混入了私有字段");
            keys.add(text(item, "key"));
        }
        check(keys.equals(Set.of(keyA, keyB, "pair:group#" + UUID_A)), "列表身份或端别有误 " + keys);
        check(query(directory, "current", null).values().isEmpty(), "未建号浏览时产生了选择");
        check(text(query(selected, "current", null), "controlPackKey").equals(keyA), "没有恢复当前选择");
        var details = inspect(directory, keyA);
        check(text(details, "name").equals("示例包") && text(details, "author").equals("作者")
                && text(details, "description").equals("资源详情") && text(details, "version").equals("1.10")
                && details.values().size() == 8 && details.get("secret").isEmpty(), "公开详情或选版错误");
        details.put("name", "changed");
        check(text(inspect(directory, keyA), "name").equals("示例包"), "外部改写污染详情");
        check(text(inspect(selected, keyB), "name").equals(ID)
                && text(query(selected, "current", null), "controlPackKey").equals(keyA), "浏览覆盖了真实选择");
        var probe = server.call(guest, "control_pack", null);
        check(text(inspect(probe, "hidden#" + UUID_B), "errorCode").equals("PACK_NOT_FOUND")
                && text(inspect(probe, "../build.json"), "errorCode").equals("INVALID_INPUT")
                && text(query(probe, "detail", data(Map.of("key", keyA, "side", "server"))), "errorCode").equals("INVALID_INPUT")
                && text(query(probe, "select", null), "errorCode").equals("INVALID_INPUT"), "越权的控制包浏览");
        check(!dirty(directory, "list") && !dirty(directory, "detail") && assets.reads(PACK + "ui/main.json") == 0,
                "浏览时提前建网或读取业务文件");
        inspect(directory, keyB);
        check(client.call(NAME, null).get("read", null).toCompletableFuture().join().values().isEmpty(), "空客户端账号");
        var empty = issue(EMPTY, null);
        check(read(empty).values().isEmpty() && read(issue(EMPTY, "gui")).values().isEmpty(), "未选包应返回空对象");
        check(ServerAccountManager.Lifecycle.remote(ALPHA).getHandle(NAME, null).getBridges().isEmpty(), "允许跨端申请");
        for (var input : List.of(data(Map.of("side", "client")), data(Map.of("key", "gui", "id", UUID_A)),
                data(Map.of("key", "../ui")), data(Map.of("key", "other:x")), data(Map.of("key", "")))) {
            check(server.call((CallIdentity.PlayerIdentity) () -> ALPHA, NAME, input).getBridges().isEmpty(), "非法申请被签发");
        }
        var section = issue(ALPHA, null);
        var web = issue(ALPHA, ":gui");
        var note = issue(ALPHA, "plain");
        var initialReads = disk.snapshot();
        var first = read(section);
        check(text(first, "gui").equals("ui/main.json") && first.get("client_only").isEmpty()
                && first.get("packinfo").isEmpty(), "返回了错误分区");
        first.put("gui", "tampered");
        check(text(read(section), "gui").equals("ui/main.json"), "外部改动污染了共享索引");
        var reads = IntStream.range(0, 24).mapToObj(i -> CompletableFuture.supplyAsync(() ->
                page(issue(ALPHA, "gui"), "resource"), Thread::startVirtualThread)).toArray(CompletableFuture[]::new);
        CompletableFuture.allOf(reads).get(10, TimeUnit.SECONDS);
        var resource = page(web, "resource");
        check(resource.getNickname("page").orElseThrow() instanceof FileRoot html && html.getStyles().size() == 1,
                "包内 HTML / CSS 未连接");
        check(assets.reads(PACK + "build.json") == 1 && assets.reads(PACK + "ui/main.json") == 1, "并发重复建网");
        check(text(read(note), "content").equals("resource note"), "非建网文件未直接返回");
        error(issue(ALPHA, "client_only"), "FEATURE_NOT_FOUND");
        error(issue(ALPHA, "bad"), "INVALID_PATH");
        error(issue(ALPHA, "cross"), "INVALID_PATH");
        error(issue(ALPHA, "nested"), "INVALID_PATH");
        error(issue(ALPHA, "missing"), "FILE_NOT_FOUND");
        error(issue(ALPHA, "no_reader"), "NO_READER");
        var otherWeb = issue(BETA, "gui");
        var otherSection = issue(BETA, null);
        var peerSection = issue(PEER, null);
        page(otherWeb, "beta");
        read(otherSection);
        read(peerSection);
        var fallback = issue(PAIR, "gui");
        check(read(fallback).values().isEmpty() && assets.reads("pair:control_pack/demo/feature.note") == 0,
                "custom 缺分区时读取了内置包");
        check(disk.snapshot().equals(initialReads), "各账号的读取重复打开了清单");
        local(custom, "pair_demo/build.json", pairedLocal.strip().replace("\"client\":", "\"server\":{},\"client\":"));
        waitDirty(fallback);
        check(!dirty(directory, "detail") && !dirty(directory, "current"), "其他包污染浏览状态");
        query(directory, "list", null);
        check(!dirty(section) && !dirty(web) && !dirty(note) && !dirty(peerSection)
                && !dirty(otherWeb) && !dirty(otherSection) && !dirty(empty), "清单变更污染了同 UUID 不同 id 的包或空账号");
        check(read(fallback).values().isEmpty(), "custom 缺少功能键时应返回空对象");
        var expectedReads = new java.util.HashMap<>(initialReads);
        expectedReads.merge(custom.resolve("pair_demo/build.json"), 1, Integer::sum);
        check(disk.snapshot().equals(expectedReads), "仅修改一个分区时重读了其他清单");
        local(local, "build.json", manifest(UUID_A, "1.10.0", "other/main.json"));
        waitDirty(section);
        waitDirty(web);
        waitDirty(note);
        waitDirty(peerSection);
        check(dirty(directory, "list") && !dirty(directory, "detail") && !dirty(directory, "current"),
                "列表未随选版刷新或旧详情通知泄漏到新预览");
        query(directory, "list", null);
        check(text(inspect(directory, keyA), "version").equals("1.10.0"), "新版元数据不可见");
        check(!dirty(otherWeb) && !dirty(otherSection) && !dirty(empty), "改版影响了同 id 不同 UUID 的包或未选包账号");
        check(text(read(peerSection), "gui").equals("other/main.json"), "同包的另一个账号未切换清单");
        check(text(read(section), "gui").equals("other/main.json"), "等价版本未优先保留本地");
        expectedReads.merge(local.resolve("build.json"), 1, Integer::sum);
        check(disk.snapshot().equals(expectedReads), "本地更新未只重读变更的清单");
        var previous = page(web, "local");
        check(!dirty(web) && text(read(note), "content").equals("local note"), "切换来源失败");
        check(previous != resource && text(resource.data(), "title").equals("resource"), "旧视图混入新版本");
        error(issue(ALPHA, "cross"), "INVALID_PATH");
        error(issue(ALPHA, "nested"), "INVALID_PATH");
        error(issue(ALPHA, "link"), "INVALID_PATH");
        var missing = issue(ALPHA, "missing");
        check(read(missing).values().isEmpty() && !dirty(missing) && Files.notExists(local.resolve("absent.json")),
                "custom 文件缺失时没有保持空结果");
        local(local, "absent.json", MAIN.formatted("restored").replace("pages/main.html", "other/pages/main.html"));
        waitDirty(missing);
        page(missing, "restored");
        var unknown = issue(ALPHA, "no_reader");
        check(read(unknown).values().isEmpty(), "未注册后缀的缺失文件应返回空数据");
        local(local, "unknown.missing", "no codec");
        waitDirty(unknown);
        error(unknown, "NO_READER");
        local(local, "other/style.css", "text { color: orange; }");
        waitDirty(web);
        check(!dirty(section) && !dirty(note), "普通文件修改污染清单和其他功能");
        check(((FileRoot) page(web, "local").getNickname("page").orElseThrow()).getStyles().getFirst()
                .source().contains("orange"), "样式依赖未重新读取");
        local(local, "readme.note", "updated");
        waitDirty(note);
        check(text(read(note), "content").equals("updated") && !dirty(note) && !dirty(web), "普通文件未独立刷新");
        check(!dirty(directory, "list") && !dirty(directory, "detail"), "普通内容修改影响了浏览目录");
        check(disk.snapshot().equals(expectedReads), "业务文件变更不应触发清单扫描");
        check(!dirty(otherWeb) && !dirty(otherSection) && !dirty(empty), "清单变化后又污染其他账号的订阅");
        local(custom, "second/other/main.json", MAIN.formatted("beta2"));
        waitDirty(otherWeb);
        page(otherWeb, "beta2");
        check(!dirty(web) && !dirty(otherSection) && !dirty(empty), "无关包更新后原文件订阅丢失或串号");
        // 一个目录从 A 改为 B，A 应退回资源包，B 则选中新版本。空账号仍不应收到通知。
        local(local, "build.json", manifest(UUID_B, "2", "other/main.json"));
        for (var active : List.of(section, peerSection, web, note, otherWeb, otherSection)) waitDirty(active);
        check(dirty(directory, "detail") && dirty(directory, "list"), "所查身份换源没有通知目录和详情");
        check(!dirty(empty), "清单修改身份影响了未选包账号");
        check(text(read(section), "gui").equals("ui/main.json") && text(read(note), "content").equals("resource note"),
                "修改身份后旧包没有回退");
        read(peerSection);
        read(otherSection);
        page(otherWeb, "local");
        page(web, "resource");
        assets.put(PACK + "ui/style.css", "text { color: violet; }");
        DefaultFiles.prepare(server.getRegistry(), Side.SERVER, config, files, assets);
        check(dirty(web) && !dirty(note) && !dirty(section) && !dirty(otherWeb) && !dirty(otherSection)
                && !dirty(peerSection) && !dirty(empty), "仅资源依赖变动时错误通知了其他功能或包");
        check(((FileRoot) page(web, "resource").getNickname("page").orElseThrow()).getStyles().getFirst()
                .source().contains("violet"), "资源重载后复用了过期 CSS");
        assets.put(PACK + "readme.note", "new resource note");
        DefaultFiles.prepare(server.getRegistry(), Side.SERVER, config, files, assets);
        check(dirty(note) && !dirty(web) && !dirty(section) && !dirty(otherWeb)
                && text(read(note), "content").equals("new resource note"), "普通资源重载未按实际依赖通知");
        local(local, "build.json", manifest(UUID_A, "1.10.0", "other/main.json"));
        for (var active : List.of(section, web, note, otherWeb, otherSection)) waitDirty(active);
        read(section);
        read(note);
        read(otherSection);
        page(web, "local");
        page(otherWeb, "beta2");
        var stable = issue(ALPHA, "stable");
        var working = stable.get("read", null).toCompletableFuture();
        try {
            held.get(8, TimeUnit.SECONDS);
            local(custom, "second/build.json", manifest(UUID_B, "1.1", "other/main.json"));
            waitDirty(otherSection);
            check(!dirty(section) && !dirty(web) && !dirty(note) && !dirty(stable), "无关包清单影响了等待中的读取");
        } finally {
            release.complete(null);
        }
        check(text(working.get(8, TimeUnit.SECONDS).get("root").orElseThrow().toJava(FileWebImport.class)
                .data(), "content").equals("stable") && !dirty(stable), "无关包换版拒绝了原包的在途查询");
        read(otherSection);
        page(otherWeb, "beta2");
        var delay = issue(ALPHA, "delay");
        var pending = delay.get("read", null).toCompletableFuture();
        try {
            started.get(8, TimeUnit.SECONDS);
            local(local, "build.json", manifest(UUID_A, "1.11", "other/main.json").replace("slow.gate", "new.gate"));
            waitDirty(section);
            check(text(read(delay).get("root").orElseThrow().toJava(FileWebImport.class).data(), "content").equals("fast"),
                    "同一功能键换路径后没有用新文件");
        } finally {
            resume.complete(null);
        }
        check(text(pending.get(8, TimeUnit.SECONDS), "errorCode").equals("REAPPLY"), "旧清单的迟到结果未被拒绝");
        read(delay);
        local(local, "new.gate", "changed");
        waitDirty(delay);
        check(text(read(delay).get("root").orElseThrow().toJava(FileWebImport.class).data(), "content").equals("changed"),
                "迟到结果覆盖了新文件的订阅");
        read(section);
        Files.delete(local.resolve("build.json"));
        waitDirty(section);
        check(!dirty(otherWeb) && !dirty(otherSection) && !dirty(empty), "删除清单污染无关包");
        page(web, "resource");
        local(local, "build.json", manifest(UUID_A, "2", "other/main.json"));
        waitDirty(web);
        page(web, "local");
        assets.items.remove(ResourceLocation.parse(PACK + "build.json"));
        assets.clientResources.remove(ResourceLocation.parse(PACK + "build.json"));
        Files.delete(local.resolve("build.json"));
        DefaultFiles.prepare(server.getRegistry(), Side.SERVER, config, files, assets);
        error(web, "PACK_NOT_FOUND");
        check(!dirty(otherWeb) && !dirty(otherSection) && !dirty(empty), "重载未变的本地包时误发脏通知");
        local(local, "build.json", manifest(UUID_A, "3", "other/main.json"));
        DefaultFiles.prepare(server.getRegistry(), Side.SERVER, config, files, assets);
        var result = page(web, "local");
        ServerAccountManager.Lifecycle.disconnect(ALPHA);
        error(web, "REAPPLY");
        try { result.path(); throw new AssertionError("旧授权仍能访问文件网"); }
        catch (IllegalStateException expected) { }
        page(issue(BETA, "gui"), "beta2");
    }
}

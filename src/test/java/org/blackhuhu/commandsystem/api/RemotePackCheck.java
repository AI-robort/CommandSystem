package org.blackhuhu.commandsystem.api;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLPaths;
import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;
import org.blackhuhu.commandsystem.api.subsystem.html.file.FileRoot;
import org.blackhuhu.commandsystem.api.subsystem.lua.LuaFile;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebImport;
import org.blackhuhu.commandsystem.backend.ClientBackend;
import org.blackhuhu.commandsystem.backend.ServerBackend;
import org.blackhuhu.commandsystem.backend.bake.BakeBackendImpl;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.database.file.CommandSystemFiles;
import org.blackhuhu.commandsystem.database.file.DefaultBuild;
import org.blackhuhu.commandsystem.database.file.build;
import org.blackhuhu.commandsystem.database.file_web.FileWebStorage;
import org.blackhuhu.commandsystem.database.network.ClientDatabaseSession;
import org.blackhuhu.commandsystem.database.network.ServerDatabaseSession;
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
import org.blackhuhu.commandsystem.subsystem.file_web.LuaWebParser;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.file_reader_write.DataFileReaderImpl;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** 两个物理目录、真实分段通道和后端。仅通过注册句柄发起玩家业务。 */
public final class RemotePackCheck {
    private static final String ID = "test:orbit";
    private static final String PACK = ID + "#1739b289-85c6-45b7-9c67-b2b047924cf6";
    private static final String MANIFEST = """
            {"packinfo":{"id":"test:orbit","uuid":"1739b289-85c6-45b7-9c67-b2b047924cf6","version":"2"},
             "client":{"gui":"ui/index.json","plain":"title.note","forbidden":"blocked.json","broken":"fail.json"},
             "server":{"secret":"private.json"}}
            """;
    private final UUID player = UUID.randomUUID();
    private final ConcurrentLinkedQueue<Runnable> events = new ConcurrentLinkedQueue<>();
    private final ArrayDeque<Part> outbound = new ArrayDeque<>(), inbound = new ArrayDeque<>();
    private final ArrayDeque<Part> held = new ArrayDeque<>();
    private boolean delayBody;
    private final DefaultFileCheck.Assets assets = new DefaultFileCheck.Assets();
    private final DataFileReaderImpl clientFiles = DefaultFileCheck.readers(Side.CLIENT);
    private final Path host;
    private final Path remote, local, cache;
    private final Path config = FMLPaths.CONFIGDIR.get();
    private ClientDatabaseSession client;
    private ServerDatabaseSession server;
    private long transferred;
    private int requests;

    private RemotePackCheck(Path host) {
        this.host = host;
        remote = build.CONTROL_PACK.resolve(host).resolve("host");
        local = build.CONTROL_PACK.resolve(config).resolve("local");
        cache = build.BAKE.resolve(config).resolve("client/remote");
        assets.put("commandsystem:defaults/build.json", "{\"server\":{},\"client\":{}}");
    }

    private void connect() {
        server = new ServerDatabaseSession(player, events::add, () -> true, part -> {
            transferred += part.bytes().length;
            if (delayBody && part.count() > 1) held.add(part);
            else inbound.add(part);
        });
        client = new ClientDatabaseSession(events::add, () -> true, part -> {
            requests++;
            outbound.add(part);
        }, System::nanoTime, player);
        server.bind();
        pump();
    }

    private void disconnect() {
        client.close();
        server.close();
        pump();
    }

    private void pump() {
        for (var task = events.poll(); task != null; task = events.poll()) task.run();
        while (!outbound.isEmpty()) server.receive(outbound.remove());
        while (!inbound.isEmpty()) client.receive(inbound.removeLast());
    }

    private void until(BooleanSupplier condition, String message) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            pump();
            check(System.nanoTime() < end, message);
            Thread.sleep(2);
        }
    }

    private DataObject await(CompletionStage<DataObject> stage) throws Exception {
        var result = stage.toCompletableFuture();
        until(result::isDone, "等待玩家句柄超时");
        return result.join();
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static DataObject data(String key) {
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("key", key));
    }

    private static String text(DataObject answer, String key) {
        return answer.get(key).orElseThrow(() -> new AssertionError("missing " + key + " " + answer.values().keySet()))
                .toJava(String.class);
    }

    private static void error(DataObject answer, String code) {
        check(code.equals(text(answer, "errorCode")), "expected " + code + " got " + text(answer, "errorCode"));
    }

    private static DataHandle control() {
        return ClientManager.getInstance().remote().getHandle("control_pack", null);
    }

    private static DataHandle feature(String feature) {
        return ClientManager.getInstance().call("get_control_build", data(feature));
    }

    private DataObject read(DataHandle handle) throws Exception { return await(handle.get("read", null)); }

    private static boolean dirty(DataHandle handle) {
        return handle.getBridges().get("read").getDirtyMark().getAsBoolean();
    }

    private static FileWebImport root(DataObject answer, String title) {
        if (answer.get("errorCode").isPresent()) throw new AssertionError("root failed " + text(answer, "errorCode"));
        var root = answer.get("root").orElseThrow().toJava(FileWebImport.class);
        check(title.equals(text(root.data(), "title")), "wrong origin " + root.path() + " " + text(root.data(), "title"));
        return root;
    }

    private static void write(Path folder, String name, String value) throws IOException {
        var file = folder.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, value);
    }

    private static void page(Path dir, String name, boolean missing) throws IOException {
        write(dir, "build.json", MANIFEST);
        write(dir, "private.json", "{\"token\":\"SERVER_PRIVATE\"}");
        write(dir, "ui/index.json", "{\"title\":\"" + name + "\",\"import\":{\"main\":\"pages/main.html\",\"again\":\"pages/main.html\"}}");
        write(dir, "ui/pages/main.html", "<import path='../style.css'/><import path='../main.lua' as='code'/><text text='" + name + "'/>");
        write(dir, "ui/style.css", "@import 'base.css'; text {color:red;}");
        write(dir, "ui/base.css", "/*" + name + "*/ text { color:green; }");
        write(dir, "ui/main.lua", "import shared.lua as common\nfunction value() return common.read() end");
        if (!missing) write(dir, "ui/shared.lua", "function read() return 37 end\n--" + "x".repeat(72000));
        write(dir, "title.note", "title " + name);
        write(dir, "blocked.json", "{\"import\":\"private.json\"}");
        write(dir, "fail.json", "{}");
    }

    private void prepare(Side side, Path root) {
        var registry = side == Side.CLIENT ? ClientManager.getInstance().getRegistry()
                : ServerAccountManager.getInstance().getRegistry();
        var files = side == Side.CLIENT ? clientFiles : DefaultFileCheck.readers(side);
        files.registerReader("note", new TextFileReader() {});
        DefaultFiles.prepare(registry, side, root, files, assets);
    }

    private void verify() throws Exception {
        connect();
        check(read(feature("gui")).values().isEmpty(), "guest obtained content");
        check(await(control().get("client", data("gui"))).values().isEmpty(), "guest obtained remote content");
        var selected = await(control().get("select", data(PACK)));
        check(PACK.equals(text(selected, "controlPackKey")), "selection failed");
        var query = control();
        error(await(query.get("client", data("secret"))), "FEATURE_NOT_FOUND");
        error(await(query.get("client", data("gui").withLocal("account", UUID.randomUUID()))), "INVALID_INPUT");
        error(await(query.get("client", data("gui").withLocal("path", "private.json"))), "INVALID_INPUT");
        error(await(query.get("client", data("forbidden"))), "FORBIDDEN");
        var header = await(query.get("client", data("gui").withLocal("check", true)));
        check(header.get("snapshot").isEmpty() && text(header, "digest").length() == 64, "header leaked bytes");
        var gui = feature("gui");
        var other = feature("gui");
        int count = requests;
        long before = transferred;
        var a = gui.get("read", null);
        var b = other.get("read", null);
        var first = root(await(a), "server");
        root(await(b), "server");
        check(requests - count == 2 && transferred - before > 72000, "parallel full request count " + (requests - count));
        var html = first.getNickname("main").orElseThrow();
        check(html instanceof FileRoot && html == first.getNickname("again").orElseThrow()
                && html.parents().getFirst() == first, "typed HTML or aliases missing");
        var code = (LuaFile) html.getNickname("code").orElseThrow();
        check(code.getLuaImports().get("common").getLuaSource().contains("37"), "lua graph incomplete");
        check(html.children().stream().anyMatch(child -> child.path().endsWith("style.css")
                && text(child.children().getFirst().data(), "content").contains("server")), "css graph incomplete");
        check(!dirty(gui) && !dirty(other), "freshly baked handles dirty");
        Path baked = cache.resolve(text(header, "cache") + ".bake");
        check(Files.isRegularFile(baked) && !Files.exists(local), "missing product or modified local pack");
        var plain = feature("plain");
        check("title server".equals(text(read(plain), "content")), "plain reply failed");
        var date = Files.getLastModifiedTime(baked);
        disconnect();
        try { first.data(); throw new AssertionError("old node not revoked"); }
        catch (IllegalStateException expected) { }
        connect();
        before = transferred;
        gui = feature("gui");
        root(read(gui), "server");
        check(transferred - before < 5000 && Files.getLastModifiedTime(baked).equals(date), "cache hit retransmitted bytes");
        var active = gui;
        var separate = feature("plain");
        check("title server".equals(text(read(separate), "content")), "plain cache failed");
        var system = new CallIdentity.SystemIdentity() {};
        error(await(ServerBackend.getInstance().function(system, "bake {\"request\":\"control_pack:gui\"}")), "FORBIDDEN");
        check(await(ClientBackend.getInstance().function(system, "bake {\"request\":\"control_pack:gui\"}"))
                .values().isEmpty(), "targeted client command failed");
        Files.writeString(baked, "broken");
        until(() -> dirty(active), "damaged cache not notified");
        root(read(active), "server");
        check(Files.size(baked) > 72000 && !dirty(active), "cache repair failed");
        write(remote, "ui/shared.lua", "function read() return 99 end");
        until(() -> dirty(active), "server dependency not forwarded");
        var latest = root(read(active), "server");
        check(((LuaFile) latest.getNickname("main").orElseThrow().getNickname("code").orElseThrow())
                .getLuaImports().get("common").getLuaSource().contains("99"), "stale remote Lua");
        check(!dirty(separate), "unrelated feature was invalidated");
        var healthy = Files.readAllBytes(baked);
        write(remote, "ui/index.json", "{\"import\":\"../../outside.json\"}");
        until(() -> dirty(active), "changed entry did not invalidate");
        error(read(active), "INVALID_PATH");
        check(java.util.Arrays.equals(healthy, Files.readAllBytes(baked)), "invalid import damaged cache");
        page(remote, "server", false);
        prepare(Side.SERVER, host);
        root(read(active), "server");
        write(remote, "other.json", "{\"title\":\"v3\"}");
        write(remote, "build.json", MANIFEST.replace("\"2\"", "\"3\"").replace("ui/index.json", "other.json"));
        until(() -> dirty(active), "server manifest version not forwarded");
        root(read(active), "v3");
        write(remote, "build.json", MANIFEST);
        until(() -> dirty(active), "server manifest restore not observed");
        root(read(active), "server");
        page(local, "local", true);
        write(local, "build.json", MANIFEST.replace("\"plain\":\"title.note\",", ""));
        prepare(Side.CLIENT, config);
        until(() -> dirty(active), "new local pack not observed");
        check("title server".equals(text(read(separate), "content")), "missing local key did not use server entry");
        root(read(active), "server");
        write(local, "ui/shared.lua", "function read() return 75 end");
        until(() -> dirty(active), "missing local dependency not observed");
        count = requests;
        root(read(active), "local");
        check(requests == count, "local hit used network");
        write(local, "fail.json", "{");
        error(read(feature("broken")), "READ_FAILED");
        check(requests == count, "corrupt file caused remote fallback");
        Files.delete(local.resolve("ui/shared.lua"));
        until(() -> dirty(active), "deleted local dependency not observed");
        var old = root(read(active), "server");
        byte[] beforeSwitch = Files.readAllBytes(baked);
        write(remote, "ui/shared.lua", "function read() return 101 end\n--" + "z".repeat(78000));
        until(() -> dirty(active), "change before rebind not observed");
        delayBody = true;
        var delayed = active.get("read", null);
        until(() -> !held.isEmpty(), "response did not reach delayed transfer");
        var switched = await(control().get("select", data(PACK)));
        check(PACK.equals(text(switched, "controlPackKey")), "same-pack account creation failed");
        delayBody = false;
        inbound.addAll(held);
        held.clear();
        pump();
        error(await(delayed), "REAPPLY");
        check(java.util.Arrays.equals(beforeSwitch, Files.readAllBytes(baked)), "stale transfer overwrote product");
        try { old.data(); throw new AssertionError("same-pack new account kept old authorization"); }
        catch (IllegalStateException expected) { }
        var fresh = await(control().get("client", data("gui").withLocal("check", true)));
        check(!text(header, "cache").equals(text(fresh, "cache")), "reused old account cache partition");
        var note = await(control().get("client", data("plain").withLocal("check", true)));
        var batch = "bake {\"request\":[\"control_pack:gui\",\"control_pack:plain\",\"control_pack:gui\"]}";
        count = requests;
        error(await(ServerBackend.getInstance().function(system, batch)), "FORBIDDEN");
        error(await(ClientBackend.getInstance().function(system,
                "bake {\"request\":[\"control_pack:gui\",\"control_pack:invalid/path\"]}")), "INVALID_ARGUMENT");
        check(requests == count, "invalid batch started a remote read");
        check(await(ClientBackend.getInstance().function(system, batch)).values().isEmpty(), "batch exposed data or failed");
        check(requests - count == 4, "expected one header and one body per distinct feature");
        check(Files.size(cache.resolve(text(fresh, "cache") + ".bake")) > 78000
                && Files.size(cache.resolve(text(note, "cache") + ".bake")) == note.get("size").orElseThrow().toJava(Long.class),
                "batch completed before both products were ready");
        before = transferred;
        error(await(ClientBackend.getInstance().function(system,
                "bake {\"request\":[\"control_pack:secret\",\"control_pack:gui\"]}")), "FEATURE_NOT_FOUND");
        root(read(active), "server");
        check("title server".equals(text(read(feature("plain")), "content")) && transferred - before < 5000,
                "batch result unavailable or fetched a complete graph again");

        // 只重载资源内容，清单不变。缺失的资源依赖恢复后，原句柄应回到本端。
        var path = "example:control_pack/overlay/";
        assets.put(path + "build.json", MANIFEST.replace("\"2\"", "\"9\"")
                .replace("\"client\":", "\"copyToLocal\":false,\"client\":"));
        assets.put(path + "ui/index.json", "{\"title\":\"resource\",\"import\":\"missing.json\"}");
        prepare(Side.CLIENT, config);
        root(read(active), "server");
        assets.put(path + "ui/missing.json", "{}");
        prepare(Side.CLIENT, config);
        until(() -> dirty(active), "missing packaged dependency not restored");
        root(read(active), "resource");
    }

    public static void main(String[] args) throws Exception {
        FMLPaths.loadAbsolutePaths(Files.createTempDirectory("commandsystem-remote-"));
        var rules = RegistryScan.rules();
        RegistryScan.scan(VersionRegistrationCheck.read(JsonFileReader.class, TextFileReader.Html.class,
                TextFileReader.Css.class, TextFileReader.Lua.class, DefaultBuild.class, DefaultBuild.ResourceHandle.class,
                CommandSystemFiles.class, CommandSystemFiles.Handle.class, ControlPack.class, ControlPackHandle.class,
                GetControlBuildHandle.class, FileWebStorage.class, FileWebStorage.Handle.class, JsonWebParser.class,
                HtmlWebParser.class, CssWebParser.class, LuaWebParser.class, BakeBackendImpl.class), Dist.CLIENT, "remote", rules);
        RegistryScan.registerMembers(rules, Dist.CLIENT);
        var host = Files.createTempDirectory("commandsystem-host-");
        var services = new TestFileServices();
        try (services) {
            var run = new RemotePackCheck(host);
            ServerAccountManager.Lifecycle.start(null, new WorldAccounts(), id -> run.server.bind());
            ClientManager.Lifecycle.start();
            ClientBackend.Lifecycle.start(run.events::add, System::nanoTime);
            ServerBackend.Lifecycle.start(run.events::add, System::nanoTime);
            try {
                page(run.remote, "server", false);
                run.prepare(Side.SERVER, host);
                run.prepare(Side.CLIENT, run.config);
                run.verify();
            } finally {
                run.disconnect();
                ClientBackend.Lifecycle.stop();
                ServerBackend.Lifecycle.stop();
                ClientManager.Lifecycle.stop();
                ServerAccountManager.Lifecycle.stop();
            }
        }
        System.out.println("RemotePackCheck passed: full graph, authorization, hash hit, recovery, atomic cache, version isolation");
    }
}

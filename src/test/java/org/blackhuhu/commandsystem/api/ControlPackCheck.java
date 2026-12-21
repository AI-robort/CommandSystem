package org.blackhuhu.commandsystem.api;

import net.minecraft.nbt.CompoundTag;
import net.neoforged.fml.util.thread.SidedThreadGroups;
import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity.PlayerIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileModule;
import org.blackhuhu.commandsystem.database.ClientFixture;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.database.ServerFixture;
import org.blackhuhu.commandsystem.database.cache.BakeFileReader;
import org.blackhuhu.commandsystem.database.cache.BakeFileWriter;
import org.blackhuhu.commandsystem.database.server.AccountSavedData;
import org.blackhuhu.commandsystem.network.database.ClientSession;
import org.blackhuhu.commandsystem.network.database.ServerSession;
import org.blackhuhu.commandsystem.register_list.FileCodecRegister;
import org.blackhuhu.commandsystem.subsystem.file_reader_write.JsonFileReader;
import org.blackhuhu.commandsystem.util.file_reader_write.DataFileReaderImpl;
import org.blackhuhu.commandsystem.util.infrastructure.file_watch.FileWatchServiceImpl;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.blackhuhu.commandsystem.api.DatabaseCheck.*;

/** 两端使用不同的实际目录，并经分段网络通道、账号数据表和真实的客户端烘焙队列调用。 */
final class ControlPackCheck {
    private static final String HANDLE = "control_pack";
    private static final String SELECTED = "controlPackKey";
    private static final String BLUE = "demo:pack#4b72b1a9-86bc-47da-bef2-36a12a9631dc";
    private static final String RED = "demo:pack#c1f798d2-5ab7-413e-9a14-68fa22d9176b";

    private static void put(Path root, String name, String json) throws Exception {
        var file = root.resolve("custom").resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, json);
    }

    private static String build(String pack, String version, String client, String server) {
        return """
                {"packinfo":{"id":"demo:pack","uuid":"%s","version":"%s"},"client":{%s},"server":{%s}}
                """.formatted(pack.split("#")[1], version, client, server);
    }

    private static DataObject feature(String key) { return object("key", key); }

    private static String value(DataObject answer) {
        if (answer.get("errorCode").isPresent()) throw new AssertionError("control_pack returned " + code(answer));
        return text(answer.get("data").orElseThrow().toJava(DataObject.class), "label");
    }

    private static void matches(DataObject answer, String name, String path) {
        check(name.equals(value(answer)) && path.equals(text(answer, "path")), "control_pack path/data " + name);
    }

    private static DataHandle server(PlayerIdentity player, String feature) {
        return ServerAccountManager.getInstance().call(player, HANDLE, feature == null ? null : feature(feature));
    }

    private static final class Wire implements AutoCloseable {
        final ConcurrentLinkedQueue<Part> requests = new ConcurrentLinkedQueue<>();
        final ConcurrentLinkedQueue<Part> replies = new ConcurrentLinkedQueue<>();
        final ConcurrentLinkedQueue<Runnable> main = new ConcurrentLinkedQueue<>();
        final ClientSession down = ClientFixture.connect(requests::add);
        final ServerSession up;

        Wire(UUID player) throws Exception {
            up = ServerFixture.connect(player, replies::add, main::add);
            ServerFixture.onBindingChanged(id -> { if (player.equals(id)) up.bind(); });
            up.bind();
            pump(() -> true);
        }

        void pump(BooleanSupplier done) throws Exception {
            DatabaseBakeCheck.until(() -> {
                while (!requests.isEmpty()) up.receive(requests.remove());
                while (!main.isEmpty()) main.remove().run();
                while (!replies.isEmpty()) down.receive(replies.remove());
                return done.getAsBoolean();
            });
        }

        DataObject get(DataHandle handle, String op, DataObject input) throws Exception {
            var pending = handle.get(op, input).toCompletableFuture();
            pump(pending::isDone);
            return await(pending);
        }

        DataObject read(DataHandle handle) throws Exception { return get(handle, "read", null); }

        @Override public void close() {
            down.close();
            up.close();
        }
    }

    static void run() throws Exception {
        var base = Files.createTempDirectory("control-packs-");
        var host = base.resolve("host");
        var local = base.resolve("local");
        String visible = "\"gui\":\"ui/main.json\",\"missing\":\"ui/missing.json\",\"bonus\":\"ui/bonus.json\"";
        String logic = "\"gui\":\"private.json\",\"tech_pack\":\"tech.json\",\"bad\":\"../red/secrets.json\"";
        put(host, "old/build.json", build(BLUE, "1.9", "", ""));
        put(host, "blue/build.json", build(BLUE, "1.10", visible, logic));
        put(host, "blue/private.json", "{\"label\":\"server-gui\"}");
        put(host, "blue/tech.json", "{\"label\":\"tech\"}");
        put(host, "blue/ui/main.json", "{\"label\":\"server-client\"}");
        put(host, "blue/ui/missing.json", "{\"label\":\"from-host\"}");
        put(host, "blue/ui/bonus.json", "{\"label\":\"bonus\"}");
        put(host, "red/build.json", build(RED, "1", "\"gui\":\"home.json\"", "\"gui\":\"secrets.json\""));
        put(host, "red/home.json", "{\"label\":\"red-fallback\"}");
        put(host, "red/secrets.json", "{\"label\":\"red-server\"}");
        put(host, "invalid/build.json", "{\"packinfo\":{\"id\":\"ignored\"}}");
        put(local, "different/build.json", build(BLUE, "1.10", "\"gui\":\"screen.json\",\"missing\":\"missing.json\"", ""));
        put(local, "different/screen.json", "{\"label\":\"local\"}");
        var files = new DataFileReaderImpl();
        FileCodecRegister.install(files);
        var hostScans = new AtomicInteger();
        var clientScans = new AtomicInteger();
        var remoteWrites = new AtomicInteger();
        files.registerReader("json", path -> {
            if (path.endsWith("build.json")) (path.startsWith(host) ? hostScans : clientScans).incrementAndGet();
            return new JsonFileReader().read(path);
        });
        files.registerWriter("csb", (path, data) -> {
            if (path.startsWith(local.resolve("cache/client/remote"))) {
                check(Thread.currentThread().getName().equals("CommandSystem-Bake-client"), "wrong bake thread");
                remoteWrites.incrementAndGet();
            }
            new BakeFileWriter().write(path, data);
        });
        var saved = new AccountSavedData();
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        PlayerIdentity first = () -> a, second = () -> b;
        try (var serverWatch = new FileWatchServiceImpl(SidedThreadGroups.SERVER);
             var clientWatch = new FileWatchServiceImpl(SidedThreadGroups.CLIENT)) {
            serverWatch.start();
            clientWatch.start();
            ServerFixture.start(saved, host, files, serverWatch);
            ClientFixture.start(local, files, clientWatch);
            try {
                var db = ServerAccountManager.getInstance();
                var client = ClientManager.getInstance();
                ServerFixture.login(a);
                ServerFixture.login(b);
                var table = db.getDataTable(db.getAccountUuid(first));
                check(table.getAccount().equals(db.getAccountUuid(first)) && client.getPlayerAccount().getAccount() == null,
                        "account id scope");
                check(table.fileRegistry().has(HANDLE) && !table.has(HANDLE, FileModule.class), "wrong registry");
                var one = server(first, null);
                var two = server(second, null);
                check(hostScans.get() == 0 && table.getInstance().isEmpty(), "eager initialization");
                await(CompletableFuture.allOf(one.get("current", null).toCompletableFuture(),
                        two.get("current", null).toCompletableFuture()));
                check(hostScans.get() == 4, "expected one server scan: " + hostScans);
                check(code(await(server(first, "gui").get("read", null))).equals("NO_SELECTION"), "empty selection");
                check(text(await(two.get("select", object(SELECTED, RED))), SELECTED).equals(RED), "choose red");
                check(rejected(server(first, "../gui")) && rejected(server(first, "server:gui"))
                        && rejected(db.call(first, HANDLE, object("path", "custom/red/secrets.json"))), "untrusted lookup");
                try (var wire = new Wire(a)) {
                    var manage = client.call(HANDLE, null);
                    check(BLUE.equals(text(wire.get(manage, "select", object(SELECTED, BLUE)), SELECTED)), "client choose");
                    check(BLUE.equals(text(await(one.get("current", null)), SELECTED)), "server choice");
                    check(code(await(one.get("select", object(SELECTED, "bogus")))).equals("PACK_NOT_FOUND"), "unknown pack");
                    matches(await(server(first, ":gui").get("read", null)), "server-gui", "control_pack:blue/private.json");
                    matches(await(server(second, "gui").get("read", null)), "red-server", "control_pack:red/secrets.json");
                    check(code(await(server(first, "bad").get("read", null))).equals("INVALID_PATH"), "escape allowed");
                    var ui = client.call(HANDLE, feature(":gui"));
                    var answer = wire.read(ui);
                    matches(answer, "local", "control_pack:different/screen.json");
                    var remote = client.remote().getHandle(HANDLE, feature("gui"));
                    var reply = wire.read(remote);
                    matches(reply, "server-gui", "control_pack:blue/private.json");
                    reply.put("path", "spoof");
                    matches(wire.read(remote), "server-gui", "control_pack:blue/private.json");
                    matches(wire.read(client.remote().getHandle(HANDLE, feature("tech_pack"))), "tech", "control_pack:blue/tech.json");
                    check(code(wire.read(client.call(HANDLE, feature("tech_pack")))).equals("FEATURE_NOT_FOUND"), "side leak");
                    var missing = client.call(HANDLE, feature("missing"));
                    matches(wire.read(missing), "from-host", "control_pack:blue/ui/missing.json");
                    var bonus = client.call(HANDLE, feature("bonus"));
                    matches(wire.read(bonus), "bonus", "control_pack:blue/ui/bonus.json");
                    check(clientScans.get() == 1 && hostScans.get() == 4, "repeated build scan");
                    await(ClientFixture.flush());
                    var baked = new HashSet<String>();
                    try (var paths = Files.list(local.resolve("cache/client/remote"))) {
                        for (var path : paths.toList()) baked.add(value(new BakeFileReader().read(path)));
                    }
                    check(baked.containsAll(List.of("bonus", "from-host", "tech", "server-gui")) &&
                            remoteWrites.get() >= 4, "incomplete client bake " + baked);
                    System.out.println("ControlPackCheck client baked remote snapshots " + baked);

                    put(host, "blue/ui/bonus.json", "{\"label\":\"refreshed\"}");
                    wire.pump(bonus.getBridges().get("read").getDirtyMark());
                    matches(wire.read(bonus), "refreshed", "control_pack:blue/ui/bonus.json");
                    put(local, "different/missing.json", "{\"label\":\"now-local\"}");
                    wire.pump(missing.getBridges().get("read").getDirtyMark());
                    matches(wire.read(missing), "now-local", "control_pack:different/missing.json");
                    Files.delete(local.resolve("custom/different/screen.json"));
                    wire.pump(ui.getBridges().get("read").getDirtyMark());
                    matches(wire.read(ui), "server-client", "control_pack:blue/ui/main.json");
                    put(host, "blue/other.json", "{\"label\":\"new-path\"}");
                    put(host, "blue/build.json", build(BLUE, "1.11", visible.replace("ui/main.json", "other.json"), logic));
                    wire.pump(ui.getBridges().get("read").getDirtyMark());
                    matches(wire.read(ui), "new-path", "control_pack:blue/other.json");
                    check(hostScans.get() == 8, "changed manifest should trigger exactly one rescan");
                    await(one.get("select", object(SELECTED, RED)));
                    wire.pump(ui.getBridges().get("read").getDirtyMark());
                    matches(wire.read(ui), "red-fallback", "control_pack:red/home.json");
                    matches(wire.read(remote), "red-server", "control_pack:red/secrets.json");
                    check(db.setAccount(first, db.getAccountUuid(second)), "switch account");
                    wire.pump(() -> ui.getBridges().get("read").getDirtyMark().getAsBoolean());
                    check(code(wire.read(ui)).equals("REAPPLY") && code(wire.read(remote)).equals("REAPPLY"), "old grant");
                }
            } finally {
                ClientFixture.stop();
                ServerFixture.stop();
            }
            ServerFixture.start(AccountSavedData.load(saved.save(new CompoundTag(), null)), host, files, serverWatch);
            try {
                check(text(await(server(second, null).get("current", null)), SELECTED).equals(RED), "world restore");
                matches(await(server(second, "gui").get("read", null)), "red-server", "control_pack:red/secrets.json");
            } finally {
                ServerFixture.stop();
            }
        }
        System.out.println("ControlPackCheck passed: registration, key lookup, versions, selection, side fallback, rebake, world");
    }
}

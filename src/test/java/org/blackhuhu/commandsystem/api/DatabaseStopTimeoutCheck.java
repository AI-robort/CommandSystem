package org.blackhuhu.commandsystem.api;

import net.minecraft.nbt.CompoundTag;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.storage.StorageContext;
import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.database.ClientFixture;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.database.ServerFixture;
import org.blackhuhu.commandsystem.database.server.AccountSavedData;
import org.blackhuhu.commandsystem.util.data_object.codec.SnapshotCodec;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

import static org.blackhuhu.commandsystem.api.DatabaseCheck.*;

/** 真正等待生产环境的五秒期限。一个节点挂起不能丢失同树或其他账号的新状态。 */
final class DatabaseStopTimeoutCheck {
    private static final class Task implements DataStorage {
        final CompletableFuture<Void> entered = new CompletableFuture<>();
        final CompletableFuture<Void> returned = new CompletableFuture<>();
        final String config;
        Map<String, Task> children = Map.of();
        boolean blockBeforeReturn;
        DataNode node;
        @Override public void init(StorageContext context) { node = context.node(); }

        Task(String config) { this.config = config; }

        @Override public CompletionStage<Void> stop() {
            entered.complete(null);
            if (blockBeforeReturn) returned.join();
            return returned;
        }

        void change(long value) {
            var data = object("value", value);
            if (node.hasWorld()) node.put(data);
            node.putConfig(config, data);
        }

        boolean released() {
            try { node.key(); return false; }
            catch (IllegalStateException expired) { return true; }
        }

        @Override public Supplier<? extends DataStorage> childFactory(String key) {
            return children.containsKey(key) ? () -> children.get(key) : null;
        }

        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
        @Override public boolean release(String key) { return false; }
    }

    private static long value(DataObject data) {
        return data.get("value").orElseThrow().toJava(Long.class);
    }

    private static void verify(AccountSavedData saved, UUID id, Path dir, DataFileReader files, Task task,
                               long expected, String... path) {
        var snapshot = saved.modules(id).get(List.of(path));
        check(snapshot != null && value(SnapshotCodec.decode(snapshot.bytes())) == expected,
                "wrong world value " + List.of(path));
        check(value(files.reader(dir.resolve("storage/server").resolve(id.toString()).resolve(task.config))) == expected,
                "wrong config value " + task.config);
    }

    static void run(DataFileReader files) throws Exception {
        var root = Files.createTempDirectory("stop-timeout-");
        var client = CompletableFuture.runAsync(() -> {
            try {
                client(root, files);
            } catch (Exception failure) {
                throw new AssertionError("client timeout check", failure);
            }
        });
        try {
            server(root, files);
        } finally {
            await(client);
        }
    }

    private static void client(Path root, DataFileReader files) throws Exception {
        ClientFixture.start(root, files);
        var db = ClientManager.getInstance();
        var system = db.getSystemAccount();
        var parent = new Task("parent.json");
        var slow = new Task("leaf.json");
        var session = new Task("session.json");
        var next = new Task("session.json");
        parent.children = Map.of("slow", slow);
        parent.returned.complete(null);
        next.returned.complete(null);
        var dir = root.resolve("storage/client");
        var oldPlayerFile = dir.resolve("player/session.json");
        var oldChildFile = dir.resolve("system/leaf.json");
        try {
            Files.createDirectories(oldPlayerFile.getParent());
            Files.createDirectories(oldChildFile.getParent());
            check(files.write(oldPlayerFile, object("value", 1L)) &&
                    files.write(oldChildFile, object("value", 1L)), "seed client config");
            db.registerFactory("parent", () -> parent);
            db.registerFactory("session", () -> session);
            await(db.getPlayerAccount().getDataStorage("session"));
            await(system.bridges("parent", Task.class).child("slow", Task.class)
                    .wrap((s, d) -> CompletableFuture.completedFuture(d), () -> true).prepare());
            session.change(99);
            slow.change(99);
            parent.change(2);
            var release = CompletableFuture.supplyAsync(() -> system.release("parent"));
            ClientFixture.connect(ignored -> {}).close();
            db.registerFactory("session", () -> next);
            var freshTable = db.getPlayerAccount().getDataStorage("session");
            await(session.entered);
            await(slow.entered);
            system.saveOnRelease();
            check(value(files.reader(oldChildFile)) == 1, "ongoing stop leaked a tentative configuration");
            check(!await(release) && !parent.released() && !slow.released(), "timed-out release discarded running tree");
            check(value(files.reader(dir.resolve("system/parent.json"))) == 2, "healthy parent config skipped");
            check(await(freshTable) == next && session.released(), "client switch blocked on old task");
            session.returned.complete(null);
            slow.returned.complete(null);
            system.saveOnRelease();
            check(value(files.reader(oldPlayerFile)) == 1 && value(files.reader(oldChildFile)) == 1,
                    "late completion replaced the previous configuration");
            check(system.release("parent"), "a new release attempt did not succeed");
        } finally {
            session.returned.complete(null);
            slow.returned.complete(null);
            ClientFixture.stop();
        }
        System.out.println("Client stop timeout passed: reconnect, manual release, late callback and retry");
    }

    private static void server(Path root, DataFileReader files) throws Exception {
        var saved = new AccountSavedData();
        ServerFixture.start(saved, root, files, null);
        var server = ServerAccountManager.getInstance();
        var system = server.getSystemAccount();
        var id = system.getAccount();
        var player = UUID.randomUUID();
        server.createAccount(() -> player);
        var owner = server.getAccountUuid(() -> player);
        var normal = new Task("normal.json");
        var slow = new Task("slow.json");
        var early = new Task("early.json");
        var parent = new Task("parent.json");
        var other = new Task("other.json");
        var blocked = new Task("blocked.json");
        var fresh = new Task("fresh.json");
        var onPlayer = new Task("player.json");
        var busy = new Task("busy.json");
        parent.children = Map.of("slow", slow, "normal", normal, "early", early);
        blocked.blockBeforeReturn = true;
        server.registerFactory("parent", () -> parent);
        server.registerFactory("other", () -> other);
        server.registerFactory("blocked", () -> blocked);
        server.registerFactory("fresh", () -> fresh);
        server.registerFactory("busy", () -> busy);
        server.registerFactory("player", () -> onPlayer);
        var tree = system.bridges("parent", Task.class);
        for (var key : parent.children.keySet())
            await(tree.child(key, Task.class).wrap((s, d) -> CompletableFuture.completedFuture(d), () -> true).prepare());
        await(system.getDataStorage("other"));
        await(system.getDataStorage("blocked"));
        await(system.getDataStorage("busy"));
        await(server.getDataTable(owner).getDataStorage("player"));
        for (var item : List.of(parent, normal, other, onPlayer, slow, early, blocked, busy)) item.change(1);
        server.save();
        await(system.getDataStorage("fresh"));

        for (var item : List.of(parent, normal, other, onPlayer, busy)) {
            item.change(2);
            item.returned.complete(null);
        }
        for (var item : List.of(blocked, slow, fresh, early)) item.change(99);
        early.returned.completeExceptionally(new TimeoutException("module timeout"));
        var hangingRead = new CompletableFuture<DataObject>();
        var waiting = system.bridges("busy", Task.class).wrap((s, d) -> hangingRead, () -> true).call(null);
        var start = System.nanoTime();
        var closing = CompletableFuture.runAsync(ServerFixture::stop);
        try {
            try {
                closing.get(9, TimeUnit.SECONDS);
            } catch (TimeoutException timeout) {
                throw new AssertionError("stop exceeded the shared five-second budget", timeout);
            }
            long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            check(millis >= 4800 && millis < 9000, "unexpected shutdown duration " + millis);
            for (var item : List.of(parent, normal, other, onPlayer, blocked, slow, fresh, busy))
                check(item.entered.isDone(), "missing stop notification " + item.config);
            check(!slow.returned.isDone() && !blocked.returned.isDone(), "changed module-owned futures");
            for (var item : List.of(parent, normal, other, onPlayer, slow, early, blocked, fresh, busy))
                check(item.released(), "closed node still usable " + item.config);
            try {
                slow.change(999L);
                throw new AssertionError("late submission accepted after timeout");
            } catch (IllegalStateException expected) {}
            check(!saved.modules(id).containsKey(List.of("fresh")) &&
                    Files.notExists(root.resolve("storage/server").resolve(id.toString()).resolve(fresh.config)),
                    "timeout created a snapshot without a previous value");
            System.out.println("Parallel stop timeout elapsed " + millis + " ms");
        } finally {
            for (var item : List.of(slow, blocked, fresh)) item.returned.complete(null);
            hangingRead.complete(object("value", 99L));
            await(closing);
        }
        check(code(await(waiting)).equals("REAPPLY"), "late reply used a closed table");
        var restored = AccountSavedData.load(saved.save(new CompoundTag(), null));
        verify(restored, id, root, files, parent, 2, "parent");
        verify(restored, id, root, files, normal, 2, "parent", "normal");
        verify(restored, id, root, files, slow, 1, "parent", "slow");
        verify(restored, id, root, files, early, 1, "parent", "early");
        verify(restored, id, root, files, blocked, 1, "blocked");
        verify(restored, id, root, files, busy, 1, "busy");
        verify(restored, id, root, files, other, 2, "other");
        verify(restored, owner, root, files, onPlayer, 2, "player");
        System.out.println("DatabaseStopTimeoutCheck passed: prior snapshots, healthy sibling, account, late completion");
    }
}

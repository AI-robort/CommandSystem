package org.blackhuhu.commandsystem.api;

import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.storage.StartupPlan;
import org.blackhuhu.commandsystem.api.database.storage.StorageLifecycle;
import org.blackhuhu.commandsystem.api.database.storage.StoragePersistence;
import org.blackhuhu.commandsystem.api.database.storage.StorageContext;
import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity.PlayerIdentity;
import org.blackhuhu.commandsystem.database.ClientFixture;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.database.ServerFixture;
import org.blackhuhu.commandsystem.database.server.AccountSavedData;
import org.blackhuhu.commandsystem.util.data_object.codec.SnapshotCodec;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.blackhuhu.commandsystem.api.DatabaseCheck.*;

/** 用可控的暂停点模拟常驻任务。关服必须先通知 stop，不能先等待会被 stop 唤醒的桥。 */
final class DatabaseStopCheck {
    private static final String TASK = "test:running";
    private static final String FILE = "runtime/state.json";

    private static class Running implements DataStorage {
        final CompletableFuture<Void> signaled = new CompletableFuture<>();
        final CompletableFuture<Void> settled = new CompletableFuture<>();
        final AtomicInteger stops = new AtomicInteger();
        volatile long state;
        DataNode node;
        volatile int submissions;
        volatile boolean started;

        @Override public void init(StorageContext context) {
            node = context.node();
            init(context.data(), context::load);
        }
        @Override public void init(DataObject data, Runnable load) { load.run(); }

        @Override public void load(Reader input) {
            var value = input.hasWorld() ? input.world() : input.config(FILE);
            value.ifPresent(data -> state = number(data));
        }

        @Override public void start() { started = true; }

        @Override public CompletionStage<Void> stop() {
            stops.incrementAndGet();
            signaled.complete(null);
            return settled.orTimeout(10, TimeUnit.SECONDS).thenRun(() -> advance(state + 1));
        }

        void advance(long next) {
            var value = object("n", next);
            if (node.hasWorld()) node.put(value);
            else node.putConfig(FILE, value);
            state = next;
            submissions++;
        }

        boolean released() {
            try { node.key(); return false; }
            catch (IllegalStateException expired) { return true; }
        }
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
        @Override public boolean release(String key) { return false; }
    }

    static void run(DataFileReader files) throws Exception {
        check(StorageLifecycle.class.isAssignableFrom(DataStorage.class)
                && StoragePersistence.class.isAssignableFrom(DataStorage.class), "missing storage interfaces");
        var root = Files.createTempDirectory("storage-stop-");
        shutdown(root, files);
        lateInit(root, files);
        queuedUpdate(root, files);
        manualRelease(root, files);
        failure(root, files);
        destroyedAccount(root, files);
        reconnect(root, files);
        System.out.println("DatabaseStopCheck passed: async stop, last snapshot, concurrent init, update, release, failure, account removal and reconnect");
    }

    private static long number(DataObject data) {
        return data.get("n").orElseThrow().toJava(Long.class);
    }

    private static long saved(AccountSavedData data, UUID owner, String... path) {
        return number(SnapshotCodec.decode(data.modules(owner).get(List.of(path)).bytes()));
    }

    private static void shutdown(Path root, DataFileReader files) throws Exception {
        var saved = new AccountSavedData();
        UUID id = UUID.randomUUID();
        PlayerIdentity player = () -> id;
        var parent = new Running() {
            @Override public Supplier<? extends DataStorage> childFactory(String key) { return Running::new; }
        };
        var system = new Running();
        var unused = new AtomicInteger();
        ServerFixture.start(saved, root, files, null);
        var db = ServerAccountManager.getInstance();
        db.createAccount(player);
        var uuid = db.getAccountUuid(player);
        var table = db.getDataTable(uuid);
        var sys = db.getSystemAccount();
        db.registerFactory(TASK, () -> parent);
        db.registerFactory("system-task", () -> system);
        db.registerFactory("unused", () -> { unused.incrementAndGet(); return new Running(); });
        sys.bridges("unused", Running.class);
        var plan = (StartupPlan) await(sys.getDataStorage(StartupPlan.KEY));
        plan.require(uuid, TASK, "leaf");
        plan.require(sys.getAccount(), "system-task");
        ServerFixture.ready();
        var leaf = (Running) table.getInstance().stream().filter(s -> s != parent).findFirst().orElseThrow();
        check(leaf.started && !parent.started && system.started, "unexpected startup set");
        ServerFixture.disconnect(id);
        check(!leaf.signaled.isDone(), "player disconnect stopped an offline task");
        leaf.advance(41);
        db.save();
        check(saved(saved, uuid, TASK, "leaf") == 41 && !leaf.signaled.isDone(), "normal save interrupted task");
        var lastWrite = new CompletableFuture<Void>();
        var active = table.bridges(TASK, Running.class).child("leaf", Running.class)
                .wrap((s, input) -> s.signaled.thenApply(v -> object("n", 1L)), () -> true);
        var operation = active.call(null);
        var other = sys.bridges("system-task", Running.class)
                .wrap((s, input) -> lastWrite.thenApply(v -> object("n", 2L)), () -> true).call(null);
        check(!operation.toCompletableFuture().isDone() && !table.release(TASK), "in-flight release");
        db.save();
        check(leaf.submissions == 1 && !leaf.signaled.isDone(), "normal save called back into a running module");
        var closing = CompletableFuture.runAsync(ServerFixture::stop);
        try {
            await(CompletableFuture.allOf(leaf.signaled, parent.signaled, system.signaled));
            check(number(await(operation)) == 1L, "stop did not wake active operation");
            check(!closing.isDone() && leaf.submissions == 1, "early close before final frame");
            parent.settled.complete(null);
            leaf.settled.complete(null);
            system.settled.complete(null);
            check(!closing.isDone() && !leaf.released(), "lost pending short operation");
            lastWrite.complete(null);
            await(other);
            await(closing);
            check(leaf.released() && system.released() && leaf.stops.get() == 1 && system.stops.get() == 1
                    && parent.stops.get() == 1 && unused.get() == 0, "stop count or unwanted lazy creation");
            check(saved(saved, uuid, TASK, "leaf") == 42 && saved(saved, saved.snapshot().system(), "system-task") == 1,
                    "world snapshot was taken before stop completed");
        } finally {
            for (var item : List.of(parent, leaf, system)) {
                item.signaled.complete(null);
                item.settled.complete(null);
            }
            lastWrite.complete(null);
            await(closing);
        }
    }

    private static void lateInit(Path root, DataFileReader files) throws Exception {
        var entered = new CompletableFuture<Void>();
        var resume = new CompletableFuture<Void>();
        var task = new Running() {
            @Override public void init(DataObject data, Runnable load) {
                entered.complete(null);
                resume.join();
            }
        };
        ServerFixture.start(new AccountSavedData(), root, files, null);
        var db = ServerAccountManager.getInstance();
        db.registerFactory(TASK, () -> task);
        var table = db.getSystemAccount();
        var observer = new Running();
        observer.settled.complete(null);
        db.registerFactory("observer", () -> observer);
        await(table.getDataStorage("observer"));
        var bridge = table.bridges(TASK, Running.class).wrap((s, input) -> {
            check(!s.signaled.isDone(), "stop ran before all accepted operations were dispatched");
            return s.signaled.thenApply(v -> object("n", 1L));
        }, () -> true);
        var first = bridge.call(null);
        await(entered);
        var second = bridge.call(null);
        var closing = CompletableFuture.runAsync(ServerFixture::stop);
        try {
            await(observer.signaled);
            check(!task.signaled.isDone(), "stop during init");
            resume.complete(null);
            await(first);
            await(second);
            check(!closing.isDone() && task.submissions == 0, "did not wait for late stop");
        } finally {
            resume.complete(null);
            task.signaled.complete(null);
            task.settled.complete(null);
            await(closing);
        }
        check(task.stops.get() == 1 && task.released(), "missing stop on late initialization");
    }

    /** update 等旧桥完成，新桥等 update。停止通知不能被排在 update 后面的新桥堵住。 */
    private static void queuedUpdate(Path root, DataFileReader files) throws Exception {
        ServerFixture.start(new AccountSavedData(), root, files, null);
        var db = ServerAccountManager.getInstance();
        var task = new Running();
        db.registerFactory(TASK, () -> task);
        var table = db.getSystemAccount();
        var entered = new CompletableFuture<Void>();
        var handled = new AtomicInteger();
        var bridge = table.bridges(TASK, Running.class).wrap((s, data) -> {
            handled.incrementAndGet();
            entered.complete(null);
            return s.signaled.thenApply(ignored -> object("n", s.state));
        }, () -> true);
        var first = bridge.call(null);
        await(entered);
        var refresh = table.update(TASK, object("n", 1L));
        var second = bridge.call(null);
        var closing = CompletableFuture.runAsync(ServerFixture::stop);
        try {
            await(task.signaled);
            await(first);
            await(refresh);
            check(code(await(second)).equals("REAPPLY") && handled.get() == 2,
                    "accepted operations must finish without retrying a stale read after shutdown");
            check(code(await(bridge.call(null))).equals("REAPPLY"), "new call during shutdown");
            check(!closing.isDone() && task.submissions == 0, "save before last snapshot");
        } finally {
            task.signaled.complete(null);
            task.settled.complete(null);
            await(closing);
        }
        check(task.stops.get() == 1 && task.submissions == 1, "duplicate or missing stop on update");
    }

    private static void manualRelease(Path root, DataFileReader files) throws Exception {
        var instances = new ArrayList<Running>();
        ServerFixture.start(new AccountSavedData(), root, files, null);
        var db = ServerAccountManager.getInstance();
        db.registerFactory(TASK, () -> {
            var item = new Running();
            instances.add(item);
            return item;
        });
        var table = db.getSystemAccount();
        var first = (Running) await(table.getDataStorage(TASK));
        first.advance(7);
        var release = CompletableFuture.supplyAsync(() -> table.release(TASK));
        try {
            await(first.signaled);
            var next = table.getDataStorage(TASK).toCompletableFuture();
            check(!next.isDone() && !release.isDone() && !table.release(TASK), "reused a stopping object");
            first.settled.complete(null);
            check(await(release), "idle release");
            var second = (Running) await(next);
            check(first != second && second.state == 8 && first.stops.get() == 1 && first.released(), "release order");
        } finally {
            instances.forEach(s -> s.settled.complete(null));
            ServerFixture.stop();
        }
    }

    private static void failure(Path root, DataFileReader files) throws Exception {
        var saved = new AccountSavedData();
        var bad = new Running();
        var good = new Running();
        ServerFixture.start(saved, root, files, null);
        var db = ServerAccountManager.getInstance();
        var sys = db.getSystemAccount();
        db.registerFactory("bad", () -> bad);
        db.registerFactory("good", () -> good);
        await(sys.getDataStorage("bad"));
        await(sys.getDataStorage("good"));
        bad.advance(5);
        db.save();
        bad.advance(99);
        good.advance(10);
        bad.settled.completeExceptionally(new IllegalStateException("expected stop failure"));
        good.settled.complete(null);
        try {
            ServerFixture.stop();
            throw new AssertionError("close must report stop failure");
        } catch (CompletionException expected) {
            check(saved(saved, sys.getAccount(), "bad") == 5 && saved(saved, sys.getAccount(), "good") == 11,
                    "failed stop corrupted a snapshot or skipped healthy tree");
        }
    }

    private static void destroyedAccount(Path root, DataFileReader files) throws Exception {
        var saved = new AccountSavedData();
        ServerFixture.start(saved, root, files, null);
        var db = ServerAccountManager.getInstance();
        var id = UUID.randomUUID();
        db.createAccount(() -> id);
        var owner = db.getAccountUuid(() -> id);
        db.registerFactory(TASK, Running::new);
        var task = (Running) await(db.getDataTable(owner).getDataStorage(TASK));
        check(ServerFixture.destroy(owner), "destroy account");
        await(task.signaled);
        var closing = CompletableFuture.runAsync(ServerFixture::stop);
        try {
            awaitShutdownStart(ServerAccountManager::getInstance);
            check(!closing.isDone(), "server ignored a retiring account");
        } finally {
            task.settled.complete(null);
            await(closing);
        }
        check(task.stops.get() == 1 && task.released() && !saved.snapshot().accounts().contains(owner)
                && saved.modules(owner).isEmpty(), "duplicate stop or resurrected destroyed account");
    }

    private static void reconnect(Path root, DataFileReader files) throws Exception {
        ClientFixture.start(root, files);
        var db = ClientManager.getInstance();
        db.registerFactory(TASK, Running::new);
        var previous = (Running) await(db.getPlayerAccount().getDataStorage(TASK));
        previous.advance(15);
        ClientFixture.connect(ignored -> {}).close();
        var next = db.getPlayerAccount().getDataStorage(TASK).toCompletableFuture();
        try {
            await(previous.signaled);
            check(!next.isDone(), "new session read stale config while stop was pending");
            previous.settled.complete(null);
            var current = (Running) await(next);
            check(current.state == 16 && previous.released(), "client stop did not publish final config");
            current.settled.complete(null);
        } finally {
            previous.settled.complete(null);
            ClientFixture.stop();
        }
    }
}

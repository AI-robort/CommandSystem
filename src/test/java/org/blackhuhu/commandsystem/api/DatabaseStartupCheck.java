package org.blackhuhu.commandsystem.api;

import net.minecraft.nbt.CompoundTag;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.storage.StartupPlan;
import org.blackhuhu.commandsystem.api.database.storage.StorageContext;
import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity.PlayerIdentity;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.database.ServerFixture;
import org.blackhuhu.commandsystem.database.server.AccountSavedData;
import org.blackhuhu.commandsystem.database.table.StorageSnapshot;
import org.blackhuhu.commandsystem.util.data_object.codec.SnapshotCodec;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.function.Predicate;
import java.util.function.Supplier;

import static org.blackhuhu.commandsystem.api.DatabaseCheck.*;

/** 先写出真实系统表快照，重启后不登录玩家，验证恢复范围和跨账号的启动顺序。 */
final class DatabaseStartupCheck {
    private final List<String> events = new CopyOnWriteArrayList<>();
    private final CompletableFuture<Void> delayed = new CompletableFuture<>();
    private final CompletableFuture<Void> allowInit = new CompletableFuture<>();
    private final CompletableFuture<Void> leafReady = new CompletableFuture<>();
    private UUID other;
    private boolean fail;
    private volatile Thread startupThread;

    private final class Task implements DataStorage.Parent {
        private final String name;
        private DataTable owner;
        private DataNode node;
        private long value;

        Task(String name) { this.name = name; }

        @Override public void attach(DataTable table, Predicate<String> releaseChild) { owner = table; }

        @Override public void init(StorageContext context) {
            node = context.node();
            context.load();
            if (name.equals("slow")) {
                delayed.complete(null);
                allowInit.join();
                if (fail) throw new IllegalStateException("test init failure");
            }
            events.add("init " + name);
            if (name.equals("leaf") && value == 42) leafReady.complete(null);
        }

        @Override public void start() {
            check(Thread.currentThread() == startupThread, "start must run on the world thread");
            check(owner.getInstance().contains(this), "start before instance publication");
            if (name.equals("leaf")) {
                var peer = ServerAccountManager.getInstance().getDataTable(other);
                if (!fail) check(peer.getInstance().stream().anyMatch(s -> s instanceof Task t && t.name.equals("slow")),
                        "start before peer init");
                check(value == 42, "load must precede start");
            }
            if (name.equals("flat")) {
                var self = owner.getDataStorage("tree/leaf").toCompletableFuture();
                check(self.isDone() && self.join() == this, "start must see its own initialized instance");
            }
            events.add("start " + name);
        }

        @Override public void load(DataObject data) { value = data.get("value").orElseThrow().toJava(Long.class); }
        @Override public boolean release(String key) { return false; }
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
        @Override public Supplier<? extends DataStorage> childFactory(String key) {
            return name.equals("tree") && key.equals("leaf") ? () -> new Task("leaf") : null;
        }
    }

    private void setup(AccountSavedData saved, Path root, DataFileReader files) {
        ServerFixture.start(saved, root, files, null);
        var server = ServerAccountManager.getInstance();
        server.registerFactory("tree", () -> new Task("tree"));
        server.registerFactory("tree/leaf", () -> new Task("flat"));
        server.registerFactory("slow", () -> new Task("slow"));
        server.registerFactory("idle", () -> new Task("idle"));
        server.registerFactory("system", () -> new Task("system"));
        events.clear();
    }

    private static StartupPlan plan() throws Exception {
        return (StartupPlan) await(ServerAccountManager.getInstance().getSystemAccount().getDataStorage(StartupPlan.KEY));
    }

    private void ready() {
        startupThread = Thread.currentThread();
        ServerFixture.ready();
    }

    static void run(DataFileReader files) throws Exception {
        new DatabaseStartupCheck().verify(files);
    }

    private void verify(DataFileReader files) throws Exception {
        var root = Files.createTempDirectory("database-startup-");
        var saved = new AccountSavedData();
        var p = UUID.randomUUID();
        var q = UUID.randomUUID();
        var deleted = UUID.randomUUID();
        PlayerIdentity first = () -> p, second = () -> q;
        UUID unbound, removed;
        setup(saved, root, files);
        try {
            var db = ServerAccountManager.getInstance();
            ready();
            check(db.getSystemAccount().getInstance().size() == 1 && events.isEmpty(), "only the system entrance");
            db.createAccount(first);
            db.createAccount(second);
            db.createAccount(() -> deleted);
            unbound = db.getAccountUuid(first);
            other = db.getAccountUuid(second);
            removed = db.getAccountUuid(() -> deleted);
            var a = db.getDataTable(unbound);
            var bridge = a.bridges("tree", Task.class).child("leaf", Task.class)
                    .write((s, input) -> CompletableFuture.completedFuture(() -> {
                        var next = object("value", 42L);
                        s.node.put(next);
                        s.value = 42;
                        return next;
                    }), () -> true, ignored -> true);
            await(bridge.call(null));
            await(a.getDataStorage("idle"));
            check(db.setAccount(first, other), "unbind original account");
            var plan = plan();
            check(plan.require(unbound, "tree", "leaf") && !plan.require(unbound, "tree", "leaf"), "dedup");
            plan.require(unbound, "tree/leaf");
            plan.require(other, "slow");
            plan.require(db.getSystemAccount().getAccount(), "system");
            plan.require(other, "idle");
            check(plan.remove(other, "idle"), "remove");
            plan.require(removed, "idle");
            check(ServerFixture.destroy(removed), "remove an account still referenced by the startup plan");
            check(events.stream().noneMatch(e -> e.startsWith("start")), "normal creation must not call start");
            db.save();
        } finally {
            ServerFixture.stop();
        }

        var snapshot = saved.save(new CompoundTag(), null);
        saved = AccountSavedData.load(snapshot);
        check(!saved.snapshot().players().containsValue(unbound), "test must cover an unbound account");
        setup(saved, root, files);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var db = ServerAccountManager.getInstance();
            var pending = CompletableFuture.runAsync(this::ready, executor);
            try {
                await(delayed);
                await(leafReady);
                check(!pending.isDone() && events.stream().noneMatch(e -> e.startsWith("start")),
                        "start crossed unfinished init " + events);
                check(!db.getDataTable(unbound).release("tree"), "active recovery target was released");
            } finally {
                allowInit.complete(null);
            }
            await(pending);
            check(events.size() == 9 && events.subList(0, 5).stream().allMatch(e -> e.startsWith("init ")),
                    "all five nodes should be initialized before any start " + events);
            check(events.subList(5, 9).equals(List.of("start leaf", "start flat", "start slow", "start system")),
                    "wrong recovery set " + events);
            check(db.getDataTable(unbound).getInstance().size() == 3 && db.getDataTable(other).getInstance().size() == 1,
                    "idle or wrong account loaded");
            check(!saved.snapshot().accounts().contains(removed), "deleted account was recreated");
            var before = List.copyOf(events);
            ServerFixture.ready();
            db.Load();
            ServerFixture.login(p);
            ServerFixture.disconnect(p);
            check(events.equals(before), "login and rebinding must not rerun start");
            await(db.getDataTable(other).update("slow", object("refresh", true)));
            check(events.size() == before.size() + 1 && events.getLast().equals("init slow"), "update reran start");
            check(db.getDataTable(unbound).release("tree"), "recovery did not release its temporary hold");
            await(db.getDataTable(unbound).getDataStorage("tree"));
            check(events.getLast().equals("init tree") && events.size() == before.size() + 2,
                    "normal reload must not rerun start");
            var plan = plan();
            for (var target : plan.targets()) plan.remove(target.account(), target.path().toArray(String[]::new));
        } finally {
            ServerFixture.stop();
        }

        setup(AccountSavedData.load(saved.save(new CompoundTag(), null)), root, files);
        try {
            ready();
            check(events.isEmpty() && plan().targets().isEmpty(), "cleared plan resurrected after shutdown");
        } finally {
            ServerFixture.stop();
        }

        fail = true;
        setup(AccountSavedData.load(snapshot), root, files);
        try {
            ready();
            check(!events.contains("start slow") && events.contains("start leaf"), "failed init was started or blocked peers");
        } finally {
            ServerFixture.stop();
        }
        var broken = AccountSavedData.load(snapshot);
        var system = broken.snapshot().system();
        var damagedPlan = new StorageSnapshot(SnapshotCodec.encode(object("invalid", true)));
        broken.storeModules(system, Map.of(List.of(StartupPlan.KEY), damagedPlan));
        setup(broken, root, files);
        try {
            ready();
            check(events.isEmpty(), "damaged plan must not start tasks");
            await(ServerAccountManager.getInstance().getDataTable(unbound).getDataStorage("idle"));
            check(events.equals(List.of("init idle")), "damaged plan disabled ordinary storage");
        } finally {
            ServerFixture.stop();
        }
        check(damagedPlan.equals(broken.modules(system).get(List.of(StartupPlan.KEY))), "damaged plan was overwritten");
        System.out.println("DatabaseStartupCheck passed: persisted plan, unbound account, all-init barrier, dedup and isolation");
    }
}

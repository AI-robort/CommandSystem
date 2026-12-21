package org.blackhuhu.commandsystem.api;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.database.ServerFixture;
import org.blackhuhu.commandsystem.database.server.AccountSavedData;
import org.blackhuhu.commandsystem.database.table.StorageSnapshot;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

import static org.blackhuhu.commandsystem.api.DatabaseCheck.*;

/** 通过管理器、句柄和权限桥测试。每次重启都重新编解码主世界的 NBT。 */
final class DatabaseStorageCheck {
    private static final CallIdentity.SystemIdentity SYSTEM = new CallIdentity.SystemIdentity() {};
    private static final List<String> events = new CopyOnWriteArrayList<>();
    private static boolean failLoad;
    private static boolean badData;

    static class Store implements DataStorage {
        final String name;
        long value;

        Store(String name) { this.name = name; }

        @Override public void init(DataObject data, Runnable load) {
            events.add("init " + name);
            load.run();
        }
        @Override public void load(DataObject data) {
            events.add("load " + name);
            if (failLoad && name.equals("leaf")) throw new IllegalStateException("load failure");
            value = number(data.get("nested").orElseThrow().toJava(DataObject.class));
        }
        @Override public DataObject save() {
            events.add("save " + name);
            return object("nested", badData && name.equals("leaf") ? object("raw", new Object()) : object("n", value));
        }
        @Override public void saveOnRelease() { events.add("release " + name); }
        @Override public Supplier<? extends DataStorage> childFactory(String key) { return () -> new Store(key); }
        @Override public boolean has(String key, Class<?> type, Class<?>... other) { return false; }
        @Override public boolean release(String key) { return false; }

        CompletionStage<DataObject> read(DataObject data) {
            return CompletableFuture.completedFuture(object("n", value));
        }

        CompletionStage<Supplier<DataObject>> write(DataObject data) {
            long n = number(data);
            var wait = data.get("gate").map(field -> field.toJava(Gate.class)).orElse(null);
            if (wait != null) wait.entered.complete(null);
            return (wait == null ? CompletableFuture.completedFuture(null) : wait.resume).thenApply(ignored -> () -> {
                value = n;
                return object("n", n);
            });
        }
    }

    private static final class Gate {
        final CompletableFuture<Void> entered = new CompletableFuture<>();
        final CompletableFuture<Void> resume = new CompletableFuture<>();
    }

    private static void start(AccountSavedData saved, Path cache, DataFileReader files) {
        ServerFixture.start(saved, cache, files, null);
        var server = ServerAccountManager.getInstance();
        server.registerFactory("tree", () -> new Store("tree"));
        server.registerFactory("tree/branch/leaf", () -> new Store("flat"));
        server.registerHandle("values", (table, key, request) -> {
            var root = table.bridges("tree", Store.class);
            var leaf = root.child("branch", Store.class).child("leaf", Store.class);
            var flat = table.bridges("tree/branch/leaf", Store.class);
            return table.handle(Map.of(
                    "leaf", leaf.wrap(Store::read, () -> true),
                    "set", leaf.write(Store::write, () -> true, data -> data != null),
                    "flat", flat.wrap(Store::read, () -> true),
                    "setFlat", flat.write(Store::write, () -> true, data -> data != null)));
        });
    }

    private static DataHandle handle(CallIdentity id) {
        return ServerAccountManager.getInstance().call(id, "values", null);
    }

    private static long number(DataObject data) {
        return data.get("n").orElseThrow(() -> new AssertionError(data.values().keySet())).toJava(Long.class);
    }

    private static AccountSavedData reload(AccountSavedData saved) {
        return AccountSavedData.load(saved.save(new CompoundTag(), null));
    }

    static void run(DataFileReader files) throws Exception {
        var cache = Files.createTempDirectory("storage-check-");
        UUID p = UUID.randomUUID(), q = UUID.randomUUID();
        CallIdentity.PlayerIdentity first = () -> p, second = () -> q;
        var saved = new AccountSavedData();
        start(saved, cache, files);
        UUID a, b;
        try {
            var server = ServerAccountManager.getInstance();
            check(server.createAccount(first) && server.createAccount(second), "建号");
            a = server.getAccountUuid(first);
            b = server.getAccountUuid(second);
            // 旧格式仅保存账号、系统标识和玩家绑定。
            var old = saved.save(new CompoundTag(), null);
            check(!old.contains("storage") && !old.getList("accounts", Tag.TAG_COMPOUND).getCompound(0).contains("storage"),
                    "未加载时不应产生存储记录");
            saved = AccountSavedData.load(old);
        } finally {
            ServerFixture.stop();
        }

        start(saved, cache, files);
        try {
            var server = ServerAccountManager.getInstance();
            var h = handle(first);
            events.clear();
            check(number(await(h.get("set", object("n", 11L)))) == 11L, "旧档可写");
            check(events.equals(List.of("init tree", "init branch", "init leaf")), "旧档不能凭空恢复 " + events);
            events.clear();
            server.save();
            check(events.equals(List.of("save leaf", "save branch", "save tree")), "普通保存顺序或误释放 " + events);
            events.clear();
            check(server.getDataTable(a).release("tree"), "空闲实例应可释放");
            check(events.equals(List.of("save leaf", "release leaf", "save branch", "release branch", "save tree",
                    "release tree")), "释放顺序 " + events);
            failLoad = true;
            expectFailure(h.get("leaf", null));
            failLoad = false;
            events.clear();
            check(number(await(h.get("leaf", null))) == 11L, "释放后不能丢失数据");
            check(events.equals(List.of("init leaf", "load leaf")), "读档失败应放弃实例，下次重新初始化 " + events);
            await(h.get("setFlat", object("n", 22L)));
            await(handle(second).get("set", object("n", 33L)));
            await(handle(SYSTEM).get("set", object("n", 44L)));
            server.save();
            var valid = saved.save(new CompoundTag(), null);
            badData = true;
            try {
                server.getDataTable(a).release("tree");
                throw new AssertionError("不应发布不完整字段");
            } catch (IllegalStateException expected) {
                check(saved.save(new CompoundTag(), null).equals(valid), "保存失败覆盖了有效存档");
                await(h.get("setFlat", object("n", 23L)));
                try {
                    server.save();
                    throw new AssertionError("手动保存未报告损坏快照");
                } catch (IllegalStateException failure) {
                    check(failure.getSuppressed().length == 3, "未收集两名玩家和系统账号的存储错误");
                    check(!saved.save(new CompoundTag(), null).equals(valid), "坏模块阻止了独立根的正常保存");
                }
            } finally { badData = false; }
            check(server.setAccount(first, b) && number(await(handle(first).get("leaf", null))) == 33L, "切号隔离");
            check(server.setAccount(first, a), "切回原账号");
            expectFailure(h.getBridges().get("leaf").prepare());
        } finally {
            failLoad = false;
            badData = false;
            ServerFixture.stop();
        }

        saved = reload(saved);
        events.clear();
        start(saved, cache, files);
        try {
            var server = ServerAccountManager.getInstance();
            server.save();
            check(events.isEmpty(), "读档与再次保存必须保留未触碰的数据，不触发实例化");
        } finally {
            ServerFixture.stop();
        }

        saved = reload(saved);
        start(saved, cache, files);
        try {
            check(number(await(handle(first).get("leaf", null))) == 11L, "账号 A 的子模块数据");
            check(number(await(handle(first).get("flat", null))) == 23L, "同名扁平键不能与子路径混淆");
            check(number(await(handle(second).get("leaf", null))) == 33L, "账号 B 的子模块数据");
            check(number(await(handle(SYSTEM).get("leaf", null))) == 44L, "系统账号数据");
            var retiring = ServerAccountManager.getInstance().getDataTable(b);
            check(ServerFixture.destroy(b), "删除账号");
            // 销毁和关闭使用异步 stop，先确认旧表已释放，避免其事件混入下一轮关服断言。
            DatabaseBakeCheck.until(() -> retiring.getInstance().isEmpty());
            shutdown(first);
        } finally {
            ServerFixture.stop();
        }

        saved = reload(saved);
        start(saved, cache, files);
        try {
            check(!saved.snapshot().accounts().contains(b) && saved.modules(b).isEmpty(), "销毁后存档残留");
            check(number(await(handle(first).get("leaf", null))) == 55L, "关服未保存玩家最后一次写入");
            check(number(await(handle(SYSTEM).get("leaf", null))) == 66L, "关服未保存系统最后一次写入");
        } finally {
            ServerFixture.stop();
        }
        optionalLoad(reload(saved), cache, files, first);
        selectiveSave(reload(saved), cache, files, first);
        closeFailure(reload(saved), cache, files, first);
        System.out.println("DatabaseStorageCheck passed: legacy NBT, lazy reload, nested keys, accounts, failures and shutdown");
    }

    private static final class Selective extends Store {
        int loads;
        Runnable expired;
        boolean write;

        Selective() { super("selective"); }

        @Override public void init(DataObject data, Runnable load) {
            expired = load;
            if (data.get("restore").map(v -> v.toJava(Boolean.class)).orElse(false)) {
                load.run();
                load.run();
            }
        }

        @Override public void load(DataObject data) {
            loads++;
            super.load(data);
        }

        @Override public DataObject save() { return write ? super.save() : null; }
    }

    private static void optionalLoad(AccountSavedData saved, Path cache, DataFileReader files,
                                     CallIdentity.PlayerIdentity player) throws Exception {
        var id = saved.snapshot().players().get(player.playerUuid());
        String key = "tree/branch/leaf";
        var existing = new java.util.HashMap<>(saved.modules(id));
        existing.put(List.of("legacy"), existing.get(List.of(key)));
        // 无法解码的旧快照，未选择读档时应能正常创建，且可以原样保留。
        existing.put(List.of("ignored"), new StorageSnapshot(new byte[]{1}));
        saved.storeModules(id, existing);
        ServerFixture.start(saved, cache, files, null);
        try {
            var server = ServerAccountManager.getInstance();
            var table = server.getDataTable(id);
            server.registerFactory("legacy", () -> new Profile() {
                @Override public void load(DataObject data) {
                    throw new AssertionError("仅覆盖 load 不能触发读档");
                }
            });
            await(table.update("legacy", object("name", "initial")));
            var legacy = (Profile) await(table.getDataStorage("legacy"));
            check(text(await(legacy.read(null)), "name").equals("initial"), "单参数 init 未收到初值");
            await(table.update("legacy", object("name", "changed")));
            check(text(await(legacy.read(null)), "name").equals("changed"), "单参数 init 未收到更新");
            server.registerFactory(key, Selective::new);
            server.registerFactory("ignored", Selective::new);
            var skipped = (Selective) await(table.getDataStorage(key));
            check(skipped.loads == 0 && skipped.value == 0, "框架不应替模块自动读档");
            try {
                skipped.expired.run();
                throw new AssertionError("初始化结束后仍能用旧回调恢复");
            } catch (IllegalStateException expected) {}
            check(table.release(key), "跳过读档的实例应可释放");
            await(table.update(key, object("restore", true)));
            var restored = (Selective) await(table.getDataStorage(key));
            check(restored.loads == 1 && restored.value == 23, "主动读取应只交付一次上次快照");
            restored.value = 42;
            await(table.update(key, object("restore", true)));
            check(restored.loads == 1 && restored.value == 42, "手动更新不能回滚运行中的数据");
            check(((Selective) await(table.getDataStorage("ignored"))).loads == 0, "跳过读档不应解码");
            check(table.release("ignored"), "未使用的旧数据不可影响释放");
            await(table.update("ignored", object("restore", true)));
            expectFailure(table.getDataStorage("ignored"));
        } finally {
            ServerFixture.stop();
        }
        check(reload(saved).modules(id).equals(existing), "save 返回 null 时应保留原有快照");
        System.out.println("DataStorage opt-in load passed: skip, lazy decode, restore once, refresh and retention");
    }

    private static void selectiveSave(AccountSavedData saved, Path cache, DataFileReader files,
                                      CallIdentity.PlayerIdentity player) throws Exception {
        ServerFixture.start(saved, cache, files, null);
        try {
            var server = ServerAccountManager.getInstance();
            server.registerFactory("tree/branch/leaf", Selective::new);
            var table = server.getDataTable(server.getAccountUuid(player));
            var store = (Selective) await(table.getDataStorage("tree/branch/leaf"));
            check(store.loads == 0, "本次应跳过读档");
            store.value = 94;
            store.write = true;
        } finally {
            ServerFixture.stop();
        }
        start(reload(saved), cache, files);
        try {
            var h = handle(player);
            check(number(await(h.get("flat", null))) == 94L, "跳过读档后仍可保存新值");
            check(number(await(h.get("leaf", null))) == 55L, "保存影响了另一条存储路径");
        } finally {
            ServerFixture.stop();
        }
        System.out.println("DataStorage selective save passed: skipped load, saved new value and retained sibling");
    }

    private static void closeFailure(AccountSavedData saved, Path cache, DataFileReader files, CallIdentity first)
            throws Exception {
        start(saved, cache, files);
        try {
            var h = handle(first);
            await(h.get("set", object("n", 77L)));
            await(h.get("setFlat", object("n", 88L)));
            badData = true;
            try {
                ServerFixture.stop();
                throw new AssertionError("关服未报告无法编码的字段");
            } catch (java.util.concurrent.CompletionException expected) {
                check(expected.getCause() instanceof IllegalStateException, "未报告对应存储错误");
            }
        } finally {
            badData = false;
            ServerFixture.stop();
        }
        start(reload(saved), cache, files);
        try {
            check(number(await(handle(first).get("leaf", null))) == 55, "错误快照覆盖了原有的数据");
            check(number(await(handle(first).get("flat", null))) == 88, "另一棵树的正常快照没有写入");
        } finally {
            ServerFixture.stop();
        }
    }

    private static void shutdown(CallIdentity first) throws Exception {
        var player = new Gate();
        var system = new Gate();
        events.clear();
        var one = handle(first).get("set", object("n", 55L).withLocal("gate", player));
        var two = handle(SYSTEM).get("set", object("n", 66L).withLocal("gate", system));
        await(CompletableFuture.allOf(player.entered, system.entered));
        var stopped = CompletableFuture.runAsync(ServerFixture::stop);
        try {
            awaitShutdownStart(ServerAccountManager::getInstance);
            check(!stopped.isDone() && events.isEmpty(), "关服不应在写入前保存或返回");
            player.resume.complete(null);
            await(one);
            check(!stopped.isDone(), "遗漏系统表的在途操作");
            system.resume.complete(null);
            await(two);
        } finally {
            player.resume.complete(null);
            system.resume.complete(null);
            await(stopped);
        }
        check(events.indexOf("save leaf") >= 0 && events.indexOf("save leaf") < events.indexOf("save branch")
                && events.indexOf("save branch") < events.indexOf("save tree"), "关服保存顺序 " + events);
    }
}

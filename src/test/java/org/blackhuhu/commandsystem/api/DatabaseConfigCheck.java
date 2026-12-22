package org.blackhuhu.commandsystem.api;

import net.minecraft.nbt.CompoundTag;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.handle.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.database.registry.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity.PlayerIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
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
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.blackhuhu.commandsystem.api.DatabaseCheck.*;

/** 注册的父节点按端选择存储，下属节点独立选择 JSON。通过两端管理器和句柄读写。 */
final class DatabaseConfigCheck {
    private static final String KEY = "test:options";
    private static final String FILE = "ui/theme.json";

    @Version("1") @RegisterDatabase(KEY)
    static final class Options extends DatabaseStorageCheck.Store {
        Options() { super("root"); }

        @Override public void load(Reader input) {
            var saved = input.hasWorld() ? input.world().or(() -> input.config("defaults.json"))
                    : input.config("options.json");
            saved.ifPresent(data -> value = number(data));
        }

        @Override void publish(DataObject next) {
            if (node.hasWorld()) node.put(next);
            else node.putConfig("options.json", next);
        }

        @Override public Supplier<? extends DataStorage> childFactory(String key) {
            return "theme".equals(key) ? Theme::new : null;
        }
    }

    static final class Theme extends DatabaseStorageCheck.Store {
        Theme() { super("theme"); }

        @Override public void load(Reader input) {
            input.config(FILE).ifPresent(data -> value = number(data));
        }

        @Override void publish(DataObject next) { node.putConfig(FILE, next); }
    }

    @Version("1") @RegisterDataHandle(KEY)
    static final class Handle {
        static DataHandle getHandle(DataTable table, String key, DataObject request) {
            var root = table.bridges(key, Options.class);
            var child = root.child("theme", Theme.class);
            return table.handle(Map.of(
                    "root", root.wrap(Options::read, () -> true),
                    "setRoot", root.write(Options::write, () -> true, data -> data != null),
                    "theme", child.wrap(Theme::read, () -> true),
                    "setTheme", child.write(Theme::write, () -> true, data -> data != null)));
        }
    }

    private static long number(DataObject data) { return data.get("n").orElseThrow().toJava(Long.class); }

    private static void set(DataHandle h, long root, long theme) throws Exception {
        check(number(await(h.get("setRoot", object("n", root)))) == root, "父节点写入失败");
        check(number(await(h.get("setTheme", object("n", theme)))) == theme, "子节点写入失败");
    }

    private static void verify(DataHandle h, long root, long theme) throws Exception {
        check(number(await(h.get("root", null))) == root, "父节点恢复错误");
        check(number(await(h.get("theme", null))) == theme, "配置子节点恢复错误");
    }

    static void run(DataFileReader files) throws Exception {
        var config = Files.createTempDirectory("database-config-");
        var saved = new AccountSavedData();
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        PlayerIdentity one = () -> a, two = () -> b;
        Path first;
        Path defaults;
        UUID account;
        ServerFixture.start(saved, config, files, null);
        try {
            var db = ServerAccountManager.getInstance();
            check(db.createAccount(one) && db.createAccount(two), "配置测试建号");
            account = db.getAccountUuid(one);
            first = config.resolve("storage/server").resolve(account.toString()).resolve(FILE);
            var h = db.call(one, KEY, null);
            verify(h, 0, 0);
            check(Files.notExists(config.resolve("storage")), "读取不存在的配置不应创建目录");
            set(h, 11, 12);
            check(Files.notExists(first) && saved.modules(account).isEmpty(), "提交节点时提前写盘");
            db.save();
            check(number(files.reader(first)) == 12L, "普通保存未写出配置");
            check(saved.modules(account).keySet().equals(Set.of(List.of(KEY))), "配置子节点混入世界数据");
            var previous = saved.modules(account);
            var root = (Options) await(db.getDataTable(account).getDataStorage(KEY));
            root.value = 100; // 运行态变化但未提交，保存时不应读取此字段。
            db.save();
            check(saved.modules(account).equals(previous) && number(files.reader(first)) == 12L,
                    "表擅自采集了未提交的业务状态");
            try {
                root.node.putConfig(FILE, object("n", 99L));
                throw new AssertionError("另一节点覆盖了配置");
            } catch (IllegalArgumentException expected) {}
            submissionDuringWrite(files, db, root, first.getParent().getParent());
            retryFailedFile(files, saved, account, h, root, first);
            set(h, 11, 12);
            check(db.getDataTable(account).release(KEY), "混合存储树释放失败");
            Files.writeString(first, "{\"n\":13,\"errorCode\":\"READ_FAILED\"}");
            verify(h, 11, 13);
            // 第二个账号从配置取初值，后续只把父节点的修改保存到世界。
            defaults = config.resolve("storage/server").resolve(db.getAccountUuid(two).toString()).resolve("defaults.json");
            Files.createDirectories(defaults.getParent());
            Files.writeString(defaults, "{\"n\":20}");
            var second = db.call(two, KEY, null);
            verify(second, 20, 0);
            set(second, 21, 22);
            set(h, 14, 15);
        } finally {
            ServerFixture.stop();
        }
        check(number(files.reader(first)) == 15L, "关服未保存配置最后一次写入");
        check(Files.readString(defaults).equals("{\"n\":20}"), "导入配置后误将世界数据写回初值文件");
        saved = AccountSavedData.load(saved.save(new CompoundTag(), null));
        check(saved.modules(account).keySet().equals(Set.of(List.of(KEY))), "关服把配置内容写进了世界");
        ServerFixture.start(saved, config, files, null);
        try {
            var db = ServerAccountManager.getInstance();
            var h = db.call(one, KEY, null);
            verify(h, 14, 15);
            verify(db.call(two, KEY, null), 21, 22);
            System.out.println("DataStorage config to world passed: initial 20, reloaded 21, original file unchanged");
            check(db.getDataTable(account).release(KEY), "重新释放失败");
            Files.writeString(first, "{bad");
            expectFailure(h.getBridges().get("theme").prepare());
            db.save();
            check(Files.readString(first).equals("{bad"), "读档失败不应覆盖损坏配置");
            Files.writeString(first, "{\"n\":16}");
            verify(h, 14, 16);
        } finally {
            ServerFixture.stop();
        }
        client(config, files);
        closing(config, files);
        check(number(files.reader(first)) == 16L, "客户端改动了服务端配置");
        System.out.println("DatabaseConfigCheck passed: registered storage, mixed tree, accounts, reload, client and server");
    }

    private static void client(Path config, DataFileReader files) throws Exception {
        ClientFixture.start(config, files);
        try {
            var client = ClientManager.getInstance();
            set(client.call(KEY, null), 31, 32);
            await(client.getSystemAccount().getDataStorage(KEY));
        } finally {
            ClientFixture.stop();
        }
        var player = config.resolve("storage/client/player");
        check(number(files.reader(player.resolve(FILE))) == 32, "客户端关闭未保存配置");
        check(Files.notExists(config.resolve("storage/client/system/options.json")), "只读的系统表产生了配置文件");
        ClientFixture.start(config, files);
        try {
            var client = ClientManager.getInstance();
            verify(client.call(KEY, null), 31, 32);
            reconnect();
            failures(client.getPlayerAccount(), files, player);
        } finally {
            ClientFixture.stop();
        }
    }

    /** 旧表在途操作延迟释放，新连接不得抢先读到更早的磁盘配置。 */
    private static void reconnect() throws Exception {
        var client = ClientManager.getInstance();
        var entered = new CompletableFuture<Void>();
        var resume = new CompletableFuture<DataObject>();
        client.registerHandle("wait", (table, key, request) -> {
            var target = table.bridges(KEY, Options.class);
            return table.handle(Map.of("read", target.wrap((options, input) -> {
                entered.complete(null);
                return resume;
            }, () -> true)));
        });
        var previous = client.call(KEY, null);
        set(previous, 41, 42);
        var pending = client.call("wait", null).get("read", null);
        try {
            await(entered);
            ClientFixture.connect(ignored -> {}).close();
            check(code(await(previous.get("root", null))).equals("REAPPLY"), "旧连接应立即失效");
            var current = client.call(KEY, null);
            var read = current.get("root", null).toCompletableFuture();
            check(!read.isDone(), "新表应异步等待旧配置写完");
            resume.complete(object("n", 0L));
            await(pending);
            check(number(await(read)) == 41L, "新表读到了过期的父节点配置");
            verify(current, 41, 42);
        } finally {
            resume.complete(object("n", 0L));
        }
    }

    /** 模拟最后一个客户端写入在退出时仍处于异步准备阶段。 */
    private static void closing(Path config, DataFileReader files) throws Exception {
        ClientFixture.start(config, files);
        var entered = new CompletableFuture<Void>();
        var resume = new CompletableFuture<Void>();
        try {
            var client = ClientManager.getInstance();
            client.registerHandle("closing", (table, key, request) -> {
                var storage = table.bridges(KEY, Options.class);
                return table.handle(Map.of("last", storage.write((options, input) -> {
                    entered.complete(null);
                    return resume.thenApply(ignored -> () -> options.change(51L));
                }, () -> true, ignored -> true)));
            });
            var write = client.call("closing", null).get("last", null);
            await(entered);
            var stopped = CompletableFuture.runAsync(ClientFixture::stop);
            try {
                awaitShutdownStart(ClientManager::getInstance);
                check(!stopped.isDone(), "最后一个写入尚未完成，客户端已返回");
            } finally {
                resume.complete(null);
                await(stopped);
            }
            await(write);
            var file = config.resolve("storage/client/player/options.json");
            check(number(files.reader(file)) == 51, "客户端关闭未等待最后一次提交写入配置");
        } finally {
            resume.complete(null);
            ClientFixture.stop();
        }
    }

    /** 一个文件写入失败时，同一张表的世界快照和其他配置应正常保存。修复后无需模块再次提交。 */
    private static void retryFailedFile(DataFileReader files, AccountSavedData saved, UUID account,
                                        DataHandle handle, Options root, Path theme) throws Exception {
        var db = ServerAccountManager.getInstance();
        set(handle, 81, 82);
        root.node.putConfig("ui/pending.dbretry", object("n", 83L));
        try {
            db.save();
            throw new AssertionError("未注册的写入格式没有报告错误");
        } catch (IllegalStateException expected) {
            var world = saved.modules(account).get(List.of(KEY));
            check(number(SnapshotCodec.decode(world.bytes())) == 81 && number(files.reader(theme)) == 82,
                    "单个配置失败阻塞了同表的世界快照或其他文件");
        }
        files.registerWriter("dbretry", new org.blackhuhu.commandsystem.subsystem.file_reader_write.JsonFileWriter());
        db.save();
        var reader = new org.blackhuhu.commandsystem.subsystem.file_reader_write.JsonFileReader();
        check(number(reader.read(theme.resolveSibling("pending.dbretry"))) == 83, "保存失败后丢失待重试配置");
    }

    /** 在文件写入期间提交下一版，不能被先前的写盘完成通知清除。 */
    private static void submissionDuringWrite(DataFileReader files,
            org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.ServerAccountManager db,
            Options root, Path dir) throws Exception {
        var writes = new AtomicInteger();
        var writer = new org.blackhuhu.commandsystem.subsystem.file_reader_write.JsonFileWriter();
        String name = "latest.dbsave";
        files.registerWriter("dbsave", (path, data) -> {
            if (writes.incrementAndGet() == 1) root.node.putConfig(name, object("n", 3L));
            writer.write(path, data);
        });
        root.node.putConfig(name, object("n", 1L));
        var latest = object("n", 2L);
        root.node.putConfig(name, latest);
        latest.put("n", 99L);
        db.save();
        var reader = new org.blackhuhu.commandsystem.subsystem.file_reader_write.JsonFileReader();
        check(writes.get() == 1 && number(reader.read(dir.resolve(name))) == 2
                && number(root.node.getConfig(name).orElseThrow()) == 3, "丢失了写盘期间的变更");
        db.save();
        db.save();
        check(writes.get() == 2 && number(reader.read(dir.resolve(name))) == 3, "空闲轮次重复写盘或后续版本未保存");
    }

    private static void failures(DataTable table, DataFileReader files, Path player) throws Exception {
        var db = ClientManager.getInstance();
        String key = "test:paths";
        var storage = new DatabaseStorageCheck.Store("paths") {
            Reader reader;
            @Override public void load(Reader input) {
                reader = input;
                input.config("safe.json");
            }
        };
        db.registerFactory(key, () -> storage);
        await(table.getDataStorage(key));
        storage.node.putConfig("safe.json", object("n", 42L));
        table.saveOnRelease();
        var file = player.resolve("safe.json");
        check(number(files.reader(file)) == 42L, "配置未写入");
        expectExpired(() -> storage.reader.config("safe.json"));
        expectExpired(() -> storage.node.putConfig("safe.json", object("bad", new Object())));
        check(number(files.reader(file)) == 42L, "写入失败损坏旧文件");
        for (var unsafe : List.of("../escaped.json", "/absolute.json", "C:/escape.json", "dir/../safe.json",
                "dir\\bad.json")) {
            try {
                storage.node.putConfig(unsafe, object("n", 43L));
                throw new AssertionError("接受了非法配置路径 " + unsafe);
            } catch (IllegalArgumentException expected) {}
        }
        check(Files.notExists(player.resolveSibling("escaped.json")), "文件写到账号目录之外");
        storage.node.putConfig("unknown.unregistered", object("n", 7L));
        rejectRelease(table, key);
        files.registerWriter("unregistered", new org.blackhuhu.commandsystem.subsystem.file_reader_write.JsonFileWriter());
        storage.node.putConfig("safe.json", object("n", 43L));
        check(table.release(key) && number(files.reader(file)) == 43L
                && Files.isRegularFile(player.resolve("unknown.unregistered")), "写失败后原实例不可重试");
        expectExpired(() -> storage.node.putConfig("safe.json", object("n", 44L)));
    }

    private static void expectExpired(Runnable action) {
        try {
            action.run();
            throw new AssertionError("读写入口在回调结束后仍有效");
        } catch (IllegalStateException expected) {}
    }

    private static void rejectRelease(DataTable table, String key) {
        try {
            table.release(key);
            throw new AssertionError("必须报告配置写入错误");
        } catch (IllegalStateException expected) {
            check(table.getInstance().stream().anyMatch(s -> s instanceof DatabaseStorageCheck.Store store
                    && store.name.equals("paths")), "失败后实例已被清除");
        }
    }
}

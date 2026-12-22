package org.blackhuhu.commandsystem.api;

import net.minecraft.nbt.CompoundTag;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.storage.StorageContext;
import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity.PlayerIdentity;
import org.blackhuhu.commandsystem.database.ClientFixture;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.database.ServerFixture;
import org.blackhuhu.commandsystem.database.server.AccountSavedData;
import org.blackhuhu.commandsystem.util.data_object.codec.SnapshotCodec;

import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

import static org.blackhuhu.commandsystem.api.DatabaseCheck.*;

/** 经过公开管理器、表和受保护的写桥，验证初始化上下文与账号快照。 */
final class StorageContextCheck {
    private static final String KEY = "check:context";

    private static class Store implements DataStorage {
        DataNode node;
        StorageContext context;
        int calls;
        int loads;
        long initial;
        DataNode failedNode;
        boolean timeout;

        @Override public void init(StorageContext ctx) {
            check(node == null || node == ctx.node(), "更新时更换了实例的节点");
            context = ctx;
            node = ctx.node();
            calls++;
            initial = value(node);
            var input = ctx.data();
            if (input.get("fail").isPresent()) {
                node.put(object("n", 100L));
                node.putConfig("rejected.json", object("n", 100L));
                node.remove("a");
                failedNode = node;
                throw new IllegalArgumentException("initialization failed");
            }
            if (input.get("load").map(v -> v.toJava(Boolean.class)).orElse(false)) {
                check(text(input, "node").equals("business"), "同名业务参数丢失");
                ctx.load();
                ctx.load();
            }
        }

        @Override public void init(DataObject data, Runnable load) {
            throw new AssertionError("覆盖上下文后不应再次调用旧重载");
        }
        @Override public void load(Reader reader) { loads++; }
        @Override public Supplier<? extends DataStorage> childFactory(String key) { return Store::new; }
        @Override public boolean release(String key) { return false; }
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }

        @Override public CompletionStage<Void> stop() {
            if (!timeout) return CompletableFuture.completedFuture(null);
            node.put("a", object("n", 101L));
            return CompletableFuture.failedFuture(new TimeoutException("expected node timeout"));
        }
    }

    private static final class Generic extends Store {
        @Override public void init(Context context) {
            check(context instanceof StorageContext, "通用入口没有收到具体存储上下文");
            super.init((StorageContext) context);
        }
    }

    private static long value(DataNode node) {
        return node.get().map(data -> data.get("n").orElseThrow().toJava(Long.class)).orElse(-1L);
    }

    private static void expired(Runnable action) {
        try {
            action.run();
            throw new AssertionError("过期的访问仍然有效");
        } catch (IllegalStateException expected) {}
    }

    private static Store get(DataTable table) throws Exception {
        return (Store) await(table.getDataStorage(KEY));
    }

    static void run(DataFileReader files) throws Exception {
        var dir = Files.createTempDirectory("storage-context-");
        var saved = new AccountSavedData();
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        PlayerIdentity p = () -> first, q = () -> second;
        var args = new org.blackhuhu.commandsystem.util.data_object.DataObject(
                Map.of("node", "business", "load", true));
        ServerFixture.start(saved, dir, files, null);
        DataNode beforeClose;
        UUID id;
        try {
            var server = ServerAccountManager.getInstance();
            server.registerFactory(KEY, Store::new);
            check(server.createAccount(p) && server.createAccount(q), "账号创建");
            id = server.getAccountUuid(p);
            var table = server.getDataTable(id);
            var other = server.getDataTable(server.getAccountUuid(q));
            table.init(() -> object(KEY, args));
            check(table.getInstance().isEmpty(), "更新未加载存储触发了构造");
            Store store = get(table);
            check(store.calls == 1 && store.loads == 1 && store.node.key().equals(KEY), "错误的初始化入口");
            expired(store.context::load);
            await(table.update(KEY, args));
            check(store.calls == 2 && store.loads == 1, "更新重新读档或重复初始化");

            var root = store.node;
            var a = root.child("a");
            var input = object("n", 7L);
            a.put(input);
            input.put("n", 90L);
            root.get("a").orElseThrow().put("n", 91L);
            check(value(a) == 7 && value(root) == -1, "读取或写入引用污染快照");
            expired(() -> a.put(object("raw", new Object())));
            check(value(a) == 7, "失败写入覆盖了旧值");
            root.put("b", object("n", 8L));
            root.put(object("n", 9L));
            check(root.childKeys().equals(Set.of("a", "b")), "子键列表错误");
            check(value(a.child("b")) == -1 && value(get(other).node.child("a")) == -1, "跨分支或跨账号读取");
            for (var name : List.of("", "..", ".", "/a", "x/y", "..\\x", "C:\\x")) {
                try {
                    a.child(name);
                    throw new AssertionError("越界子键 " + name);
                } catch (IllegalArgumentException expected) {}
            }

            // 真实的下属工厂应获得准确的下一级节点，无需实现 DataStorage.Parent。
            root.put("nested", object("n", 12L));
            var nested = table.bridges(KEY, Store.class).child("nested", Store.class);
            var observed = await(nested.wrap((child, data) -> {
                check(child.node.key().equals("nested") && child.initial == 12, "下级 init 前未绑定节点");
                child.node.put("leaf", object("n", 13L));
                return CompletableFuture.completedFuture(child.node.get().orElseThrow());
            }, () -> true).call(null));
            check(observed.get("n").isPresent() && value(root.child("nested").child("leaf")) == 13,
                    "父子节点没有共享同一分支");

            expectFailure(table.update(KEY, object("fail", true)));
            check(value(root) == 9 && value(a) == 7, "失败刷新不应提交初始化期间的变更或撤销原节点");
            check(root.getConfig("rejected.json").isEmpty(), "失败刷新发布了配置");
            var failure = new Store();
            server.registerFactory("failed", () -> failure);
            await(table.update("failed", object("fail", true)));
            expectFailure(table.getDataStorage("failed"));
            expired(failure.failedNode::get);
            server.registerFactory("failed", Store::new);
            await(table.update("failed", object("retry", true)));
            check(((Store) await(table.getDataStorage("failed"))).initial == -1, "失败的初始化发布了快照");

            var wait = new CompletableFuture<DataObject>();
            var busy = table.bridges(KEY, Store.class).wrap((instance, data) -> wait, () -> true).call(null);
            a.put(object("n", 14L));
            server.save();
            var snapshot = saved.modules(id).get(List.of(KEY, "a"));
            check(snapshot != null && SnapshotCodec.decode(snapshot.bytes()).get("n").orElseThrow()
                    .toJava(Long.class) == 14, "正在执行的树阻止了独立快照保存");
            wait.complete(object("ok", true));
            await(busy);

            root.remove("a");
            expired(() -> a.put(object("n", 98L)));
            root.put("a", object("n", 15L));
            expired(a::get);
            check(value(root.child("a")) == 15 && value(root.child("b")) == 8, "同名重建串用旧快照");
            check(table.release(KEY), "空闲模块未释放");
            expired(root::get);
            var restored = get(table);
            check(restored.node != root && restored.initial == 9 && restored.loads == 1, "重建没有恢复上下文");
            beforeClose = restored.node;
            server.save();
            restored.node.put("a", object("n", 99L));
            restored.timeout = true;
            get(other).node.put("a", object("n", 55L));
        } finally {
            ServerFixture.stop();
        }
        expired(beforeClose::get);

        var reloaded = AccountSavedData.load(saved.save(new CompoundTag(), null));
        ServerFixture.start(reloaded, dir, files, null);
        try {
            var server = ServerAccountManager.getInstance();
            server.registerFactory(KEY, Generic::new);
            var node = get(server.getDataTable(id)).node;
            check(value(node.child("a")) == 15 && value(node.child("b")) == 8
                    && value(node.child("nested").child("leaf")) == 13, "重开后快照丢失或超时写入生效");
            check(value(get(server.getDataTable(server.getAccountUuid(q))).node.child("a")) == 55,
                    "其他账号未在关服时保存");
            node.remove("nested");
            server.save();
            check(!reloaded.modules(id).containsKey(List.of(KEY, "nested", "leaf")), "删除后下属记录复活");
            var table = server.getDataTable(id);
            var retry = get(table);
            retry.timeout = true;
            check(!table.release(KEY) && get(table) == retry, "手动释放超时丢弃了原实例");
            check(value(retry.node.child("a")) == 15, "超时后没有保留原快照");
            expired(() -> retry.node.put("a", object("n", 999L)));
            retry.timeout = false;
            check(table.release(KEY) && value(get(table).node.child("a")) == 15, "释放失败后无法重试");
        } finally {
            ServerFixture.stop();
        }

        ClientFixture.start(dir, files);
        try {
            var client = ClientManager.getInstance();
            client.registerFactory(KEY, Store::new);
            var table = client.getPlayerAccount();
            get(table).node.put(object("n", 1L));
            check(table.release(KEY) && get(table).initial == 1 && get(client.getSystemAccount()).initial == -1,
                    "客户端重建或表隔离错误");
        } finally {
            ClientFixture.stop();
        }
        checkpointDuringRelease(files);
        failedStop(files);
        System.out.println("StorageContextCheck passed: typed init, node isolation, independent save, rollback and reload");
    }

    private static void checkpointDuringRelease(DataFileReader files) throws Exception {
        var saved = new AccountSavedData();
        var entered = new CompletableFuture<Void>();
        var stopped = new CompletableFuture<Void>();
        ServerFixture.start(saved, Files.createTempDirectory("context-release-"), files, null);
        try {
            var db = ServerAccountManager.getInstance();
            db.registerFactory(KEY, () -> new Store() {
                @Override public CompletionStage<Void> stop() {
                    node.put(object("n", 99L));
                    entered.complete(null);
                    return stopped;
                }
            });
            db.registerFactory("peer", Store::new);
            var table = db.getSystemAccount();
            var root = get(table).node;
            root.put(object("n", 7L));
            db.save();
            var release = CompletableFuture.supplyAsync(() -> table.release(KEY));
            await(entered);
            ((Store) await(table.getDataStorage("peer"))).node.put(object("n", 12L));
            db.save();
            var stable = saved.modules(table.getAccount());
            check(stable.containsKey(List.of("peer")), "释放中的树阻塞了正常节点保存");
            check(SnapshotCodec.decode(stable.get(List.of(KEY)).bytes()).get("n").orElseThrow()
                    .toJava(Long.class) == 7, "停止过程中提前提交了未停稳的节点");
            stopped.completeExceptionally(new TimeoutException("release timeout"));
            check(!await(release) && value(root) == 7, "手动释放超时没有回到原快照");
        } finally {
            stopped.complete(null);
            ServerFixture.stop();
        }
    }

    private static void failedStop(DataFileReader files) throws Exception {
        var saved = new AccountSavedData();
        ServerFixture.start(saved, Files.createTempDirectory("context-stop-"), files, null);
        try {
            var db = ServerAccountManager.getInstance();
            db.registerFactory(KEY, () -> new Store() {
                @Override public CompletionStage<Void> stop() {
                    node.put(object("n", 99L));
                    return CompletableFuture.failedFuture(new IllegalStateException("stop failed"));
                }
            });
            db.registerFactory("healthy", Store::new);
            var table = db.getSystemAccount();
            var stale = get(table).node;
            stale.put(object("n", 10L));
            db.save();
            ((Store) await(table.getDataStorage("healthy"))).node.put(object("n", 11L));
            var id = table.getAccount();
            try {
                ServerFixture.stop();
                throw new AssertionError("关服应报告失败的 stop");
            } catch (java.util.concurrent.CompletionException expected) {
                expired(stale::get);
            }
            for (var expected : Map.of(KEY, 10L, "healthy", 11L).entrySet()) {
                var value = SnapshotCodec.decode(saved.modules(id).get(List.of(expected.getKey())).bytes());
                check(expected.getValue().equals(value.get("n").orElseThrow().toJava(Long.class)),
                        "停止失败时未按树回退 " + expected.getKey());
            }
        } finally {
            ServerFixture.stop();
        }
    }
}

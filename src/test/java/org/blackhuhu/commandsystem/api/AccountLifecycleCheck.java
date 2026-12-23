package org.blackhuhu.commandsystem.api;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.neoforged.api.distmarker.Dist;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDatabase;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.database.server.WorldAccounts;
import org.blackhuhu.commandsystem.util.data_object.codec.SnapshotCodec;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.blackhuhu.commandsystem.api.AccountBridgeCheck.*;

public final class AccountLifecycleCheck {
    private static final UUID first = UUID.randomUUID(), second = UUID.randomUUID(), host = UUID.randomUUID();
    private static final CompletableFuture<Void> waiting = new CompletableFuture<>();
    private static final ConcurrentHashMap<UUID, DataNode> late = new ConcurrentHashMap<>();
    private static final AtomicInteger loads = new AtomicInteger();

    @RegisterDatabase("task") @Version("1")
    static final class Task implements DataStorage {
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
        @Override public void load(DataNode node, DataObject initial) {
            loads.incrementAndGet();
            node.putLocal("save", (java.util.function.Consumer<DataObject>) node::put);
            if (initial != null) node.put(initial);
        }
        @Override public void update(DataNode node, DataObject data) { node.put(data); }
        @Override public CompletionStage<Void> stop(DataNode node) {
            check(Thread.currentThread().isVirtual(), "停止通知占用游戏线程");
            if (node.isSystem()) {
                node.put(number(70));
                return CompletableFuture.completedFuture(null);
            }
            node.put(number(999));
            late.put(node.getAccount(), node);
            return waiting;
        }
    }

    private static WorldAccounts legacy() {
        // 手工构造以前世界已有的键，独立于新保存器，防止读写一起改错格式。
        var tag = new CompoundTag();
        tag.putUUID("system", host);
        var players = new CompoundTag();
        players.putUUID(A.toString(), first);
        players.putUUID(B.toString(), second);
        tag.put("players", players);
        var accounts = new ListTag();
        var a = new CompoundTag();
        a.putUUID("id", first);
        var storage = new ListTag();
        storage.add(legacyEntry(7, "task"));
        storage.add(legacyEntry(4, "task", "a/b"));
        storage.add(legacyEntry(9, "task", "a", "b"));
        a.put("storage", storage);
        accounts.add(a);
        var b = new CompoundTag();
        b.putUUID("id", second);
        accounts.add(b);
        tag.put("accounts", accounts);
        return WorldAccounts.read(tag, null);
    }

    private static CompoundTag legacyEntry(int value, String... names) {
        var entry = new CompoundTag();
        var path = new ListTag();
        for (var name : names) path.add(StringTag.valueOf(name));
        entry.put("path", path);
        entry.putByteArray("data", SnapshotCodec.encode(number(value)));
        return entry;
    }

    public static void main(String[] args) throws Exception {
        var rules = RegistryScan.rules();
        RegistryScan.scan(VersionRegistrationCheck.read(Task.class), Dist.DEDICATED_SERVER, "stop", rules);
        RegistryScan.registerMembers(rules, Dist.DEDICATED_SERVER);
        var world = legacy();
        ServerAccountManager.Lifecycle.start(null, world, ignored -> {});
        try {
            var server = ServerAccountManager.getInstance();
            check(server.getAccountUuid(alice).equals(first) && server.getAccountUuid(bob).equals(second)
                    && server.getSystemAccount().getAccount().equals(host), "旧 UUID 和绑定读取错误");
            var a = server.getDataTable(first);
            var b = server.getDataTable(second);
            await(b.update("task", number(8)));
            await(b.update("task", number(12)));
            check(loads.get() == 0, "未加载的更新唤醒了实例");
            var original = await(a.getDataNode("task"));
            check(number(original.get().orElseThrow()) == 7 && number(original.get("a/b").orElseThrow()) == 4
                    && number(original.child("a").get("b").orElseThrow()) == 9, "分段路径恢复错误");
            check(number(await(b.getDataNode("task")).get().orElseThrow()) == 12, "首次加载没有使用最后一次初值");
            await(server.getSystemAccount().getDataNode("task"));
            verifyUpdates(a, original);
            @SuppressWarnings("unchecked")
            java.util.function.Consumer<DataObject> callback =
                    original.local("save").orElseThrow().toJava(java.util.function.Consumer.class);
            callback.accept(number(77));
            check(number(original.get().orElseThrow()) == 77, "生命周期回调提交失效");
            long start = System.nanoTime();
            ServerAccountManager.Lifecycle.stopping();
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            check(late.size() == 2 && elapsed >= 4500 && elapsed < 9000, "停止期限没有共用 " + elapsed);
            late.values().forEach(node -> expectInvalid(() -> node.put(number(999))));
            expectInvalid(() -> callback.accept(number(999)));
            waiting.complete(null);
            var image = WorldAccounts.read(world.save(new CompoundTag(), null), null).last();
            check(number(SnapshotCodec.decode(image.tables().get(host).get(List.of("task")).data())) == 70,
                    "正常完成的分支没有保存");
            check(number(SnapshotCodec.decode(image.tables().get(first).get(List.of("task")).data())) == 7,
                    "超时分支未回退到上次存档");
            check(image.tables().get(second).isEmpty(), "无基线却保存了超时分支");
            System.out.println("AccountLifecycleCheck passed: legacy NBT, segmented keys, in-flight updates, shared "
                    + elapsed + " ms deadline, rollback, late writes rejected");
        } finally {
            waiting.complete(null);
            ServerAccountManager.Lifecycle.stop();
        }
    }

    private static void verifyUpdates(DataTable table, DataNode original) throws Exception {
        var gate = new CompletableFuture<Void>();
        var factory = table.bridges("task", Task.class);
        var read = factory.wrap((storage, view, input) -> gate.thenCompose(nothing -> view.getDataNode("task")
                .thenApply(n -> n.get().orElseThrow())), () -> true);
        var inFlight = read.call(null);
        var update = table.update("task", number(30));
        check(!update.toCompletableFuture().isDone() && !table.release("task"), "在途读取期间发生了更新或释放");
        gate.complete(null);
        check(number(await(inFlight)) == 7, "读取看见了排在它后面的更新");
        await(update);
        check(number(original.get().orElseThrow()) == 30, "在途结束后未更新");
        var writable = new java.util.concurrent.atomic.AtomicBoolean(true);
        var ready = new CompletableFuture<Void>();
        var write = factory.write((storage, node, data) -> {
            expectInvalid(() -> node.put(number(31)));
            return ready.thenApply(v -> target -> { target.put(data); return data; });
        }, writable::get, input -> input != null);
        var issued = write.call(number(60));
        writable.set(false);
        ready.complete(null);
        check(code(await(issued)).equals("REAPPLY") && number(original.get().orElseThrow()) == 30,
                "异步准备期间撤权仍然提交");
        writable.set(true);
        check(number(await(write.call(number(50)))) == 50 && number(original.get().orElseThrow()) == 50,
                "授权提交未生效");
    }
}

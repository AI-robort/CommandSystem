package org.blackhuhu.commandsystem.api;

import net.neoforged.api.distmarker.Dist;
import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;
import org.blackhuhu.commandsystem.api.database.annotation.RegisterDataBridge;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDatabase;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.database.network.ClientDatabaseSession;
import org.blackhuhu.commandsystem.database.network.ServerDatabaseSession;
import org.blackhuhu.commandsystem.database.server.WorldAccounts;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import static org.blackhuhu.commandsystem.api.AccountBridgeCheck.*;

/** 仅模拟传输次序和时钟。分段、会话、账号绑定和签发都走正式实现。 */
public final class DatabaseChannelCheck {
    private final ConcurrentLinkedQueue<Runnable> events = new ConcurrentLinkedQueue<>();
    private final ArrayList<Part> toServer = new ArrayList<>(), toClient = new ArrayList<>();
    private final AtomicLong clock = new AtomicLong();
    private final ServerDatabaseSession server = new ServerDatabaseSession(A, events::add, () -> true, toClient::add);
    private final ClientDatabaseSession client = new ClientDatabaseSession(events::add, () -> true, toServer::add, clock::get);
    private static int writes;
    private static final java.util.concurrent.atomic.AtomicInteger localStops = new java.util.concurrent.atomic.AtomicInteger();

    @Version("1") @RegisterDatabase("network")
    public static class Store implements DataStorage {
        @Override public boolean has(String key, Class<?> type, Class<?>... more) { return false; }
        @Override public CompletionStage<Void> stop(DataNode node) {
            if (!node.hasWorld()) localStops.incrementAndGet();
            return CompletableFuture.completedFuture(null);
        }
        @RegisterDataBridge CompletionStage<DataObject> echo(DataTable table, DataObject input) {
            check(table.getAccount() != null, "跨端在客户端执行了存储方法");
            return CompletableFuture.completedFuture(input);
        }
        @RegisterDataBridge CompletionStage<DataObject> save(DataTable table, DataObject input) {
            return table.getDataNode("network").thenApply(node -> { writes++; node.put(input); return input; });
        }
        @RegisterDataBridge CompletionStage<DataObject> read(DataTable table, DataObject input) {
            return table.getDataNode("network").thenApply(node -> node.get().orElseGet(() -> number(0)));
        }
        @RegisterDataBridge CompletionStage<DataObject> privateId(DataTable table, DataObject input) {
            var nested = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("id", table.getAccount()));
            return CompletableFuture.completedFuture(new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("value", nested)));
        }
    }

    @Version("1") @RegisterDataHandle("wire")
    public static class Handle {
        static DataHandle getHandle(DataTable table, DataObject data) {
            var source = table.bridges("network", Store.class);
            return table.handle(Map.of("echo", source.wrap("echo", () -> true), "save", source.wrap("save", () -> true),
                    "read", source.wrap("read", () -> true), "private", source.wrap("privateId", () -> true)));
        }
    }

    @Version("1") @RegisterDataHandle(value = "local", localOnly = true)
    public static class Local {
        static DataHandle getHandle(DataTable table, DataObject data) { return Handle.getHandle(table, data); }
    }

    public static void main(String[] args) throws Exception {
        var rules = RegistryScan.rules();
        RegistryScan.scan(VersionRegistrationCheck.read(Store.class, Handle.class, Local.class), Dist.CLIENT, "network", rules);
        RegistryScan.registerMembers(rules, Dist.CLIENT);
        var test = new DatabaseChannelCheck();
        ClientManager.Lifecycle.start();
        ServerAccountManager.Lifecycle.start(null, new WorldAccounts(), player -> test.server.bind());
        try {
            test.run();
        } finally {
            test.client.close();
            test.server.close();
            ClientManager.Lifecycle.stop();
            ServerAccountManager.Lifecycle.stop();
        }
        System.out.println("DatabaseChannelCheck passed: mirror, reverse order, replay, fragmentation, dirty, epoch, cancellation, timeout");
    }

    private void run() throws Exception {
        var db = ServerAccountManager.getInstance();
        var manager = ClientManager.getInstance();
        server.bind();
        inbound();
        var guest = manager.remote().getHandle("wire", null);
        var initial = guest.get("read", null);
        pump(initial.toCompletableFuture()::isDone);
        check(await(initial).values().isEmpty() && !guest.getBridges().get("read").getDirtyMark().getAsBoolean(),
                "未绑定玩家不应读到私有数据");
        var attempt = guest.get("save", number(5));
        pump(attempt.toCompletableFuture()::isDone);
        check(await(attempt).values().isEmpty() && writes == 0, "未绑定玩家修改了账号数据");
        check(db.createAccount(alice) && db.createAccount(bob), "查看数据时已经创建了账号");
        inbound();
        check(guest.getBridges().get("read").getDirtyMark().getAsBoolean()
                && code(await(guest.get("read", null))).equals("REAPPLY"), "建号未刷新跨端授权");
        check(manager.remote().getHandle("local", null).getBridges().isEmpty()
                && ServerAccountManager.Lifecycle.remote(A).getHandle("local", null).getBridges().isEmpty(), "本地句柄跨端");
        var remote = manager.remote().getHandle("wire", null);
        var read = remote.getBridges().get("read");
        var prepared = read.prepare().toCompletableFuture();
        pump(() -> prepared.isDone());
        await(prepared);
        check(manager.getPlayerAccount().getInstance().isEmpty(), "跨端预热在客户端加载存储");
        var sensitive = remote.get("private", null);
        pump(sensitive.toCompletableFuture()::isDone);
        check(code(await(sensitive)).equals("UNSUPPORTED_DATA"), "嵌套字段泄露了服务端账号");
        var first = read.call(null);
        pump(first.toCompletableFuture()::isDone);
        check(number(await(first)) == 0, "初始值错误");

        var save = remote.get("save", number(12));
        runTasks();
        var duplicate = new ArrayList<>(toServer);
        outbound();
        duplicate.forEach(server::receive);
        pump(save.toCompletableFuture()::isDone);
        check(writes == 1 && number(await(save)) == 12 && read.getDirtyMark().getAsBoolean(), "重复写入或未传递脏标记");
        duplicate.forEach(server::receive);
        runTasks();
        inbound();
        check(writes == 1, "回放已完成的写入");
        var reread = read.call(null);
        pump(reread.toCompletableFuture()::isDone);
        check(number(await(reread)) == 12 && !read.getDirtyMark().getAsBoolean(), "刷新后没有置净");

        db.getSystemAccount().markSharedDirty("network");
        runTasks();
        inbound();
        check(read.getDirtyMark().getAsBoolean(), "服务端公共数据变化未传到玩家的跨端桥");
        var refreshed = read.call(null);
        pump(refreshed.toCompletableFuture()::isDone);
        check(number(await(refreshed)) == 12 && !read.getDirtyMark().getAsBoolean(), "公共数据刷新后标记未清除");

        var x = remote.get("echo", number(1));
        var y = remote.get("echo", number(2));
        runTasks();
        outbound();
        runTasks();
        check(toClient.size() == 2, "没有生成独立回包");
        Collections.reverse(toClient);
        inbound();
        check(number(await(x)) == 1 && number(await(y)) == 2, "乱序回包串号");
        byte[] bytes = new byte[96000];
        Arrays.fill(bytes, (byte) 37);
        var large = remote.get("echo", new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("bytes", bytes)));
        runTasks();
        check(toServer.size() > 1, "大对象未分段");
        Collections.reverse(toServer);
        outbound();
        runTasks();
        Collections.reverse(toClient);
        inbound();
        check(Arrays.equals(bytes, await(large).get("bytes").orElseThrow().toJava(byte[].class)), "大对象重组错误");

        var timedOut = read.call(null);
        runTasks();
        clock.addAndGet(TimeUnit.SECONDS.toNanos(31));
        client.tick();
        check(code(await(timedOut)).equals("TIMEOUT"), "超时结果错误");
        outbound();
        runTasks();
        inbound();
        var canceled = read.call(null).toCompletableFuture();
        check(canceled.cancel(false) && code(await(canceled)).equals("CANCELLED"), "取消未返回错误码");

        var local = manager.call("wire", null);
        var playerBefore = manager.getPlayerAccount();
        var systemBefore = manager.getSystemAccount();
        await(local.get("read", null));
        var late = remote.get("save", number(87));
        runTasks();
        check(db.setAccount(alice, db.getAccountUuid(bob)), "切号失败");
        inbound();
        outbound();
        runTasks();
        inbound();
        check(code(await(late)).equals("REAPPLY") && writes == 1 && read.getDirtyMark().getAsBoolean()
                && code(await(read.call(null))).equals("REAPPLY"), "旧请求进入新账号");
        check(playerBefore != manager.getPlayerAccount() && systemBefore == manager.getSystemAccount()
                && localStops.get() == 1 && code(await(local.get("read", null))).equals("REAPPLY"),
                "切号未撤销本地授权、未停止旧玩家表或更换了系统表");
        var fresh = manager.remote().getHandle("wire", null);
        var current = fresh.get("read", null);
        pump(current.toCompletableFuture()::isDone);
        check(number(await(current)) == 0, "新账号读取串号");
        var pending = fresh.get("read", null);
        runTasks();
        client.close();
        check(code(await(pending)).equals("DISCONNECTED"), "断线遗漏等待者");
    }

    private void pump(BooleanSupplier complete) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!complete.getAsBoolean()) {
            runTasks();
            outbound();
            runTasks();
            inbound();
            check(System.nanoTime() < deadline, "跨端调用超时");
            if (!complete.getAsBoolean()) Thread.sleep(1);
        }
    }

    private void runTasks() {
        for (var task = events.poll(); task != null; task = events.poll()) task.run();
    }

    private void inbound() { toClient.forEach(client::receive); toClient.clear(); }
    private void outbound() { toServer.forEach(server::receive); toServer.clear(); }
}

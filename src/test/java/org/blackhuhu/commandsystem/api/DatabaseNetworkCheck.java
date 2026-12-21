package org.blackhuhu.commandsystem.api;

import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.handle.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.database.registry.RegisterDatabase;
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
import org.blackhuhu.commandsystem.network.ObjectParts;
import org.blackhuhu.commandsystem.network.database.ClientSession;
import org.blackhuhu.commandsystem.network.database.ServerSession;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.util.data_object.transport.DataObjectTransfer;

import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.blackhuhu.commandsystem.api.DatabaseCheck.*;

/** 手动驱动双向连接，可精确控制乱序、重发、取消和迟到的回包。 */
final class DatabaseNetworkCheck {
    private static final AtomicInteger commits = new AtomicInteger();
    private static volatile boolean allowed = true;
    private final ConcurrentLinkedQueue<Runnable> callbacks = new ConcurrentLinkedQueue<>();
    private final ArrayDeque<Part> requests = new ArrayDeque<>();
    private final ArrayDeque<Part> replies = new ArrayDeque<>();

    @Version("1") @RegisterDatabase("echo")
    static class Echo extends DatabaseCheck.Profile {}

    @Version("2") @RegisterDataHandle("echo")
    static class EchoHandle {
        static DataHandle getHandle(DataTable table, String key, DataObject request) {
            var target = table.bridges("echo", Echo.class);
            return table.handle(Map.of(
                    "read", target.wrap((instance, value) -> CompletableFuture.completedFuture(value), () -> allowed),
                    "write", target.write((instance, value) -> CompletableFuture.completedFuture(() ->
                            object("number", (long) commits.incrementAndGet())), () -> true, value -> value != null)));
        }
    }

    void run(DataFileReader files, boolean checkTimeout) throws Exception {
        var cache = Files.createTempDirectory("session-check-");
        UUID player = UUID.randomUUID(), another = UUID.randomUUID();
        var saved = new AccountSavedData();
        PlayerIdentity first = () -> player, second = () -> another;
        long mine;
        ServerFixture.start(saved, cache, files, null);
        try {
            var server = ServerAccountManager.getInstance();
            server.createAccount(first);
            server.createAccount(second);
            mine = await(server.call(first, "private", null).get("items", null))
                    .get("number").orElseThrow().toJava(Long.class);
            await(server.call(second, "private", null).get("items", null));
        } finally {
            ServerFixture.stop();
        }
        ClientFixture.start(cache, files);
        ServerFixture.start(saved, cache, files, null);
        var client = ClientManager.getInstance();
        var server = ServerAccountManager.getInstance();
        try (var down = ClientFixture.connect(part -> requests.add(copy(part)));
             var up = ServerFixture.connect(player, part -> replies.add(copy(part)), callbacks::add)) {
            check(rejected(client.remote().getHandle("echo", null)), "未连接不能申请");
            ServerFixture.onBindingChanged(id -> { if (id.equals(player)) up.bind(); });
            await(ServerFixture.bake());
            ServerFixture.login(player);
            await(ServerFixture.worker().flush());
            callbacks();
            check(replies.size() == 3, "重载后推送绑定、通用成品和本账号磁盘成品");
            var codec = DataObjectTypeRegister.shared();
            try (var inspect = new DataObjectTransfer(codec, ObjectParts.limits(codec))) {
                var sent = replies.stream().map(part -> inspect.accept(part).orElseThrow()).toList();
                check(sent.stream().noneMatch(message -> message.get("account").isPresent()
                        || message.get("accountUuid").isPresent()), "不下发账号字段");
                var privateItem = sent.stream().filter(message -> message.get("key").isPresent()
                        && text(message, "key").equals("private")).findFirst().orElseThrow();
                check(privateItem.get("value").orElseThrow().toJava(DataObject.class)
                        .get("number").orElseThrow().toJava(Long.class) == mine, "不得下发其他账号或系统私有成品");
            }
            deliver(down);

            var file = client.remote().getHandle("root_file", object("request", "ui/theme.json")).get("read", null);
            pump(up, down, () -> file.toCompletableFuture().isDone());
            check(code(await(file)).equals("DENIED"), "不允许通过玩家连接直接读取服务端配置目录");

            var catalog = client.remote().getHandle("catalog", null);
            var cached = catalog.get("items", null);
            incoming(up);
            callbacks();
            try (var inspect = new DataObjectTransfer(codec, ObjectParts.limits(codec))) {
                var confirmation = inspect.accept(replies.getFirst()).orElseThrow();
                check(confirmation.get("cache").isPresent() && confirmation.get("value").isEmpty(),
                        "已下发成品只返回权限复核后的标识");
            }
            pump(up, down, () -> cached.toCompletableFuture().isDone());
            check(text(await(cached), "name").startsWith("v"), "下发成品需经过服务端授权");
            var runtime = client.remote().getHandle("runtime", null).get("items", null);
            pump(up, down, () -> runtime.toCompletableFuture().isDone());
            check(code(await(runtime)).equals("NOT_TRANSFERABLE"), "运行期成品不得作为残缺结果下发");
            var firstTable = server.getDataTable(server.getAccountUuid(first));
            await(firstTable.update("profiles", object("name", "owner")));
            var forged = object("account", server.getAccountUuid(second));
            forged.put("system", true);
            var request = client.remote().getHandle("profile", forged).get("read", null);
            pump(up, down, () -> request.toCompletableFuture().isDone());
            check(text(await(request), "name").equals("owner"), "伪造账号和系统字段不能影响选表");

            var handle = client.getRegistry().remote().getHandle("echo", null);
            var read = handle.getBridges().get("read");
            var ready = read.prepare();
            pump(up, down, () -> ready.toCompletableFuture().isDone());
            await(ready);
            if (checkTimeout) {
                var lost = read.call(object("name", "lost")).toCompletableFuture();
                var delayedRequest = requests.removeFirst();
                check(code(lost.get(40, TimeUnit.SECONDS)).equals("TIMEOUT"), "等待超时应正常返回错误码");
                up.receive(delayedRequest);
                callbacks();
                deliver(down);
                check(code(lost.join()).equals("TIMEOUT") && read.getDirtyMark().getAsBoolean(), "超时忽略迟到回包");
                System.out.println("Database request timeout and late reply passed");
            }
            var earlier = read.call(object("name", "first"));
            var later = read.call(object("name", "second"));
            incoming(up);
            callbacks();
            check(replies.size() == 2, "同桥两个回包");
            down.receive(replies.removeLast());
            check(!earlier.toCompletableFuture().isDone() && text(await(later), "name").equals("second"), "后发先回");
            deliver(down);
            check(text(await(earlier), "name").equals("first"), "按序号配对");

            byte[] large = new byte[96 * 1024];
            java.util.concurrent.ThreadLocalRandom.current().nextBytes(large);
            var echo = read.call(object("bytes", large));
            check(requests.size() > 1, "实际网络分段");
            while (!requests.isEmpty()) up.receive(requests.removeLast());
            callbacks();
            while (!replies.isEmpty()) down.receive(replies.removeLast());
            check(Arrays.equals(large, await(echo).get("bytes").orElseThrow().toJava(byte[].class)), "逆序重组");

            var write = handle.get("write", object("name", "set"));
            var duplicate = requests.removeFirst();
            up.receive(duplicate);
            up.receive(duplicate);
            callbacks();
            up.receive(duplicate);
            deliver(down);
            check(await(write).get("number").isPresent() && commits.get() == 1, "重发不重复执行写入");
            check(read.getDirtyMark().getAsBoolean(), "服务端置脏通知镜像桥");
            var refresh = read.call(object("name", "updated"));
            pump(up, down, () -> refresh.toCompletableFuture().isDone());
            check(text(await(refresh), "name").equals("updated") && !read.getDirtyMark().getAsBoolean(), "镜像读取置净");

            var racing = read.call(object("name", "racing"));
            incoming(up);
            callbacks();
            var outdated = replies.removeFirst();
            firstTable.markDirty("echo");
            callbacks();
            deliver(down);
            down.receive(outdated);
            check(!racing.toCompletableFuture().isDone() && !requests.isEmpty(), "读取期间置脏需丢弃旧回包");
            pump(up, down, () -> racing.toCompletableFuture().isDone());
            check(text(await(racing), "name").equals("racing") && !read.getDirtyMark().getAsBoolean(), "新版本完成原请求");

            var cancelled = read.call(object("name", "cancel")).toCompletableFuture();
            cancelled.cancel(false);
            incoming(up);
            callbacks();
            deliver(down);
            check(code(await(cancelled)).equals("CANCELLED") && read.getDirtyMark().getAsBoolean(),
                    "取消后忽略迟到结果，并重新置脏");
            var denied = read.call(object("name", "denied"));
            allowed = false;
            incoming(up);
            callbacks();
            deliver(down);
            check(code(await(denied)).equals("REAPPLY"), "远端撤权");
            allowed = true;
            var late = read.call(object("name", "late"));
            incoming(up);
            callbacks();
            var old = replies.removeFirst();
            ServerFixture.onBindingChanged(id -> {});
            server.setAccount(first, server.getAccountUuid(second));
            var delayed = client.remote().getHandle("profile", null).get("read", null);
            pump(up, down, () -> delayed.toCompletableFuture().isDone());
            check(code(await(delayed)).equals("DENIED"), "切号通知延迟时旧连接申请不能访问新表");
            up.bind();
            callbacks();
            deliver(down);
            down.receive(old);
            check(code(await(late)).equals("REAPPLY") && code(await(read.call(null))).equals("REAPPLY"), "切号忽略旧包");
            var waiting = client.remote().getHandle("echo", null).get("read", object("x", 1L));
            down.close();
            check(code(await(waiting)).equals("DISCONNECTED"), "断线结束等待");
        } finally {
            ServerFixture.stop();
            ClientFixture.stop();
        }
        System.out.println("DatabaseNetworkCheck passed");
    }

    private static Part copy(Part part) {
        var bytes = new FriendlyByteBuf(Unpooled.buffer());
        try {
            ObjectParts.CODEC.encode(bytes, part);
            return ObjectParts.CODEC.decode(bytes);
        } finally {
            bytes.release();
        }
    }

    private void callbacks() {
        Runnable work;
        while ((work = callbacks.poll()) != null) work.run();
    }

    private void incoming(ServerSession session) {
        while (!requests.isEmpty()) session.receive(requests.removeFirst());
    }

    private void deliver(ClientSession session) {
        while (!replies.isEmpty()) session.receive(replies.removeFirst());
    }

    private void pump(ServerSession up, ClientSession down, BooleanSupplier completed) throws Exception {
        DatabaseBakeCheck.until(() -> {
            incoming(up);
            callbacks();
            deliver(down);
            return completed.getAsBoolean();
        });
    }
}

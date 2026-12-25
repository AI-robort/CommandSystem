package org.blackhuhu.commandsystem.api;

import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.blackhuhu.commandsystem.api.backend.CommandFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation.RegisterBackend;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation.RegisterCommand;
import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity.PlayerIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.backend.command.CommandDispatcher;
import org.blackhuhu.commandsystem.network.ObjectParts;
import org.blackhuhu.commandsystem.network.command.CommandSession;
import org.blackhuhu.commandsystem.util.Side;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.blackhuhu.commandsystem.api.BackendCommandCheck.*;

final class BackendNetworkCheck {
    private static final UUID PLAYER = UUID.randomUUID();
    private static final PlayerIdentity ME = () -> PLAYER;
    private static final AtomicInteger executions = new AtomicInteger();
    private static final Map<UUID, CompletableFuture<Void>> waiting = new HashMap<>();
    private final ArrayDeque<Part> toClient = new ArrayDeque<>();
    private final ArrayDeque<Part> toServer = new ArrayDeque<>();
    private final CommandDispatcher clientHost;
    private final CommandDispatcher serverHost;
    private CommandSession down;
    private CommandSession up;

    BackendNetworkCheck(CommandDispatcher clientHost, CommandDispatcher serverHost) {
        this.clientHost = clientHost;
        this.serverHost = serverHost;
    }

    @Version("1.0") @RegisterBackend(key = "net-client", side = Side.CLIENT)
    static final class Client extends BackendCommandCheck.Module {
        @RegisterCommand(template = "client hop <n:long>", side = Side.SERVER)
        CompletionStage<DataObject> hop(CommandFrame frame, DataObject args) {
            long n = number(args, "n");
            if (n == 0) return done(who(frame));
            return frame.call("server hop " + (n - 1));
        }

        @RegisterCommand(template = "client local", side = Side.CLIENT)
        CompletionStage<DataObject> local(CommandFrame frame, DataObject args) { return done(who(frame)); }

        @RegisterCommand(template = "client permit", side = Side.SERVER)
        CompletionStage<DataObject> permit(CommandFrame frame, DataObject args) {
            return frame.call("client local");
        }

        @RegisterCommand(template = "last slot", side = Side.CLIENT)
        CompletionStage<DataObject> last(CommandFrame frame, DataObject args) {
            for (int i = 0; i < 1023; i++)
                check(frame.call("client local").toCompletableFuture().getNow(null).get("who").isPresent(), "本端扣次");
            var first = frame.call("server count");
            var second = frame.call("server count");
            var third = frame.call("client local");
            return first.thenCombine(second, (a, b) -> {
                check(a.get("value").isPresent() && text(b, "errorCode").equals("CALL_LIMIT"), "跨端双花");
                return a;
            }).thenCombine(third, (a, c) -> {
                check(text(c, "errorCode").equals("CALL_LIMIT"), "交接后本端越限");
                return a;
            });
        }

        @RegisterCommand(template = "transfer <n:long>", side = Side.CLIENT)
        CompletionStage<DataObject> transfer(CommandFrame frame, DataObject args) {
            for (int i = 0; i < number(args, "n"); i++) frame.call("client local");
            return frame.call("server return");
        }
    }

    @Version("1.0") @RegisterBackend(key = "net-server", side = Side.SERVER)
    static final class Server extends BackendCommandCheck.Module {
        static int constructed;
        Server() { constructed++; }

        @RegisterCommand(template = "restricted <n:long>", side = Side.SERVER, caller = RegisterCommand.Caller.SYSTEM)
        CompletionStage<DataObject> restricted(DataObject args) { return done(args); }

        @RegisterCommand(template = "restricted remote", side = Side.CLIENT, caller = RegisterCommand.Caller.SYSTEM)
        CompletionStage<DataObject> forbidden(DataObject args) { throw new AssertionError("玩家调用了系统方法"); }

        @RegisterCommand(template = "restricted child", side = Side.SERVER)
        CompletionStage<DataObject> child(CommandFrame frame, DataObject args) { return frame.call("restricted 7"); }

        @RegisterCommand(template = "only player", side = Side.SERVER, caller = RegisterCommand.Caller.PLAYER)
        CompletionStage<DataObject> onlyPlayer(CommandFrame frame, DataObject args) { return done(who(frame)); }

        @RegisterCommand(template = "server player", side = Side.SERVER)
        CompletionStage<DataObject> player(CommandFrame frame, DataObject args) {
            var identity = (PlayerIdentity) frame.getIdentity();
            return waiting.computeIfAbsent(identity.playerUuid(), ignored -> new CompletableFuture<>())
                    .thenApply(ignored -> who(frame));
        }

        @RegisterCommand(template = "server callback", side = Side.SERVER)
        CompletionStage<DataObject> callback(CommandFrame frame, DataObject args) {
            return frame.call("client hop 0");
        }

        @RegisterCommand(template = "server hop <n:long>", side = Side.CLIENT)
        CompletionStage<DataObject> hop(CommandFrame frame, DataObject args) {
            long n = number(args, "n");
            if (n == 0) return done(who(frame));
            return frame.call("client hop " + (n - 1));
        }

        @RegisterCommand(template = "server count", side = Side.CLIENT)
        CompletionStage<DataObject> count(DataObject args) { return done(object("value", (long) executions.incrementAndGet())); }

        @RegisterCommand(template = "server return", side = Side.CLIENT)
        CompletionStage<DataObject> back(CommandFrame frame, DataObject args) {
            return frame.call("client permit");
        }

        @RegisterCommand(template = "server echo <arg>", side = Side.CLIENT)
        CompletionStage<DataObject> echo(DataObject args) { return done(args); }

        @RegisterCommand(template = "server private", side = Side.CLIENT)
        CompletionStage<DataObject> local(DataObject args) { return done(object("item", object("local", new Object()))); }

        @RegisterCommand(template = "server bytes", side = Side.CLIENT)
        CompletionStage<DataObject> bytes(DataObject args) {
            byte[] values = new byte[100000];
            new java.util.Random(1).nextBytes(values);
            return done(object("bytes", values));
        }
    }

    private static DataObject who(CommandFrame frame) {
        var player = (PlayerIdentity) frame.getIdentity();
        return object("who", player.playerUuid().toString());
    }

    private void connect() {
        down = clientHost.connect(PLAYER, () -> true, p -> toServer.add(copy(p)));
        up = serverHost.connect(PLAYER, () -> true, p -> toClient.add(copy(p)));
        pump();
    }

    void run() throws Exception {
        connect();
        var stranger = UUID.randomUUID();
        var otherMessages = new ArrayDeque<Part>();
        var other = serverHost.connect(stranger, () -> true, p -> otherMessages.add(copy(p)));
        otherMessages.clear(); // 初次绑定
        PlayerIdentity second = () -> stranger;
        expect(client().function(SYSTEM, "server count"), "FORBIDDEN");
        expect(server().function(SYSTEM, "client permit"), "FORBIDDEN");
        expect(client().function((PlayerIdentity) () -> stranger, "server count"), "FORBIDDEN");
        expect(server().function(ME, "server count"), "FORBIDDEN");
        expect(server().function(ME, "restricted invalid"), "FORBIDDEN");
        expect(server().function(SYSTEM, "only player"), "FORBIDDEN");
        expect(server().function(ME, "manual fixed extra"), "FORBIDDEN");
        expect(client().function(ME, "restricted remote"), "FORBIDDEN");
        check(Server.constructed == 0, "拒绝受限指令之前加载了后端");
        expect(server().function(SYSTEM, "server callback"), "FORBIDDEN");
        expect(server().function(ME, "restricted child"), "FORBIDDEN");
        check(number(call("restricted child"), "n") == 7, "系统子指令未继承身份");
        check(text(await(server().function(ME, "only player")), "who").equals(PLAYER.toString()), "玩家身份未生效");
        check(toClient.isEmpty() && toServer.isEmpty(), "被拒绝的调用发了包");

        var firstPlayer = server().function(ME, "server player");
        var secondPlayer = server().function(second, "server player");
        waiting.get(stranger).complete(null);
        check(!firstPlayer.toCompletableFuture().isDone() && text(await(secondPlayer), "who").equals(stranger.toString()),
                "第二位玩家完成了第一位玩家的帧");
        waiting.get(PLAYER).complete(null);
        check(text(await(firstPlayer), "who").equals(PLAYER.toString()) && Server.constructed == 1,
                "同端同模块应共用实例并独立保留身份");

        var a = client().function(ME, "server hop 32");
        var b = server().function(ME, "client permit");
        pump();
        check(text(await(a), "who").equals(PLAYER.toString()) && text(await(b), "who").equals(PLAYER.toString()),
                "双向同号请求或玩家继承");
        var loop = client().function(ME, "server hop 33");
        pump();
        expect(loop, "DEPTH_LIMIT");
        check(otherMessages.isEmpty(), "回调广播到了另一条连接");
        var onlyOther = server().function(second, "server callback");
        check(!otherMessages.isEmpty() && toClient.isEmpty(), "第二位玩家的回调路由错误");
        serverHost.disconnect(other);
        expect(onlyOther, "DISCONNECTED");
        expect(server().function(second, "server callback"), "FORBIDDEN");
        System.out.println("Two player sessions passed: shared module, isolated frames and directed callbacks");

        var last = client().function(ME, "last slot");
        var handoff = toServer.getFirst();
        up.receive(handoff);
        pump();
        check(number(await(last), "value") == 1 && executions.get() == 1, "重复接管或重置额度");
        up.receive(handoff);
        pump();
        check(executions.get() == 1, "已结束根被重复打开");

        // 交接之前全部在客户端计数。随后服务端实际方法、客户端回调和本地子调用各扣一次。
        var boundary = client().function(ME, "transfer 1021");
        pump();
        check(text(await(boundary), "who").equals(PLAYER.toString()), "跨端合计 1024 次应成功");
        var extra = client().function(ME, "transfer 1022");
        pump();
        expect(extra, "CALL_LIMIT");
        var refused = client().function(ME, "transfer 1023");
        pump();
        expect(refused, "CALL_LIMIT");

        var retry = client().function(ME, "server count");
        var original = toServer.remove();
        up.receive(original);
        toClient.clear(); // 首份确认和应答均未到达
        up.receive(original);
        pump();
        check(number(await(retry), "value") == 2 && executions.get() == 2, "重发不应重复执行业务");

        var echoA = client().function(ME, "server echo first");
        var echoB = client().function(ME, "server echo second");
        while (!toServer.isEmpty()) up.receive(toServer.removeLast());
        while (!toClient.isEmpty()) down.receive(toClient.removeLast());
        pump();
        check(text(await(echoA), "arg").equals("first") && text(await(echoB), "arg").equals("second"), "回包错配");

        var bytes = client().function(ME, "server bytes");
        while (!toServer.isEmpty()) up.receive(toServer.remove());
        check(toClient.size() > 3, "大回执没有分段");
        while (!toClient.isEmpty()) down.receive(toClient.removeLast());
        pump();
        byte[] expected = new byte[100000];
        new java.util.Random(1).nextBytes(expected);
        check(Arrays.equals(expected, await(bytes).get("bytes").orElseThrow().toJava(byte[].class)), "乱序分段");
        var local = client().function(ME, "server private");
        pump();
        expect(local, "NOT_TRANSFERABLE");

        var lost = client().function(ME, "server count");
        while (!toServer.isEmpty()) up.receive(toServer.remove());
        clock.addAndGet(TimeUnit.SECONDS.toNanos(31));
        clientHost.tick();
        serverHost.tick();
        expect(lost, "TIMEOUT");
        pump();
        expect(lost, "TIMEOUT");

        var abandoned = client().function(ME, "server count");
        var retired = toServer.remove();
        clientHost.disconnect(down);
        serverHost.disconnect(up);
        expect(abandoned, "DISCONNECTED");
        int before = executions.get();
        connect();
        up.receive(retired);
        pump();
        check(before == executions.get(), "重连后接受了旧会话的入站调用");
        var current = client().function(ME, "server count");
        pump();
        check(number(await(current), "value") == before + 1, "新连接未恢复");
        clientHost.disconnect(down);
        serverHost.disconnect(up);
        System.out.println("BackendNetworkCheck passed: 32 hops, 1024 shared calls, replay, reverse order, timeout and reconnect");
    }

    private void pump() {
        int limit = 10000;
        while (!toClient.isEmpty() || !toServer.isEmpty()) {
            check(--limit > 0, "转发未结束");
            if (!toClient.isEmpty()) down.receive(toClient.remove());
            if (!toServer.isEmpty()) up.receive(toServer.remove());
        }
    }

    private static Part copy(Part p) {
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            ObjectParts.CODEC.encode(buffer, p);
            return ObjectParts.CODEC.decode(buffer);
        } finally {
            buffer.release();
        }
    }
}

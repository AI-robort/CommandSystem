package org.blackhuhu.commandsystem.backend.command;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.thread.BlockableEventLoop;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry.Code;
import org.blackhuhu.commandsystem.api.backend.Command;
import org.blackhuhu.commandsystem.api.backend.command.CommandFrame;
import org.blackhuhu.commandsystem.api.backend.command.transport.*;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandMessage.*;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.bridge.DataHandle;
import org.blackhuhu.commandsystem.api.database.identity.DatabaseIdentity;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.backend.BackendRegistryImpl;
import org.blackhuhu.commandsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.database.bridge.BridgeValue;
import org.blackhuhu.commandsystem.network.command.CommandWire;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.util.Side;
import org.squiddev.cobalt.ValueFactory;

import java.lang.invoke.MethodHandles;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromJava;
import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromLua;

/** 手动控制收包顺序，每条消息先通过实际的 DataObject 协议。 */
public final class CommandTransportCheck {
    private static final DataCodecRegistry OBJECTS = DataObjectTypeRegister.builtins().create();
    private static final DataObject EMPTY = new org.blackhuhu.commandsystem.util.data_object.DataObject();
    private static final CommandResults RESULTS = new CommandResults(OBJECTS);
    private static final CommandWire WIRE = new CommandWire(OBJECTS);
    private static final UUID SESSION = UUID.randomUUID(), QUERY = UUID.randomUUID(), SEND = UUID.randomUUID();
    private static final Open OPEN = new Open(SESSION, 1, 3);
    private static final CommandRoute GET = new CommandRoute("remote", "query <id>", Side.CLIENT, Side.SERVER, true);
    private static final CommandRoute SET = new CommandRoute("remote", "submit <id>", Side.CLIENT, Side.SERVER, false);
    private static final AtomicInteger executed = new AtomicInteger();
    private static final CompletableFuture<DataObject> future = new CompletableFuture<>();
    private static final BridgeValue stored = new BridgeValue(EMPTY, data -> {}, () -> {});
    private static boolean allowed = true;

    private static final class Peer implements CommandChannel.Peer {
        final Deque<CommandMessage> sent = new ArrayDeque<>();
        public boolean active() { return true; }
        public Optional<ServerPlayer> player() { return Optional.empty(); }
        public void send(CommandMessage message) { sent.addLast(copy(message)); }
        <T extends CommandMessage> T take(Class<T> type) { return type.cast(sent.removeFirst()); }
    }

    public static final class Local implements Module {
        @Override public void init(DataObject data) {}
        @Override public void saveOnRelease() {}
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
        @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) { return Optional.empty(); }
        @Override public boolean release(String key) { return false; }

        @Command(template = "in <key:string>", side = Side.SERVER)
        DataObject echo(CommandFrame frame, DataObject args) {
            check(frame.source().side() == Side.SERVER && frame.player().isEmpty(), "来源不符");
            return args.with("calls", fromJava(OBJECTS, executed.incrementAndGet()));
        }

        @Command(template = "in local", side = Side.CLIENT)
        DataObject local(DataObject args) { throw new AssertionError("跨端进入本地入口"); }

        @Command(template = "pending", side = Side.SERVER)
        CompletionStage<DataObject> deferred(DataObject args) {
            executed.incrementAndGet();
            return future;
        }

        @Command(template = "large", side = Side.SERVER)
        DataObject large(DataObject args) { return args.with("large", fromJava(OBJECTS, new byte[4 * 1024 * 1024 + 1])); }

        @Command(template = "protected <id>", side = Side.SERVER)
        DataObject change(CommandFrame frame, DataObject args) {
            try (var handle = frame.database().open(frame.identity(), "local:only", EMPTY)) {
                var data = handle.call("apply", args);
                // 普通 Java 数据写入时即编码。用缺少 Lua 编解码器的快照测试回执序列化失败时回滚。
                if (args.get("id").orElseThrow().toJava(String.class).equals("invalid")) {
                    var pending = fromLua(OBJECTS, new DataType("test:unregistered", 1), ValueFactory.valueOf(1));
                    return data.with("unregistered", pending);
                }
                return data.withLocal("reference", this);
            }
        }

        DataHandle open(DatabaseIdentity identity, DataObject request, DataHandle.Builder builder) {
            if (!allowed) throw new SecurityException("已撤权");
            check(identity.side() == Side.CLIENT, "远端调用必须使用执行端身份证");
            return builder.bind("apply", EMPTY, data -> {
                stored.set(data);
                return data;
            }).build();
        }
    }

    private static CommandMessage copy(CommandMessage msg) {
        return WIRE.decode(OBJECTS.objectCodec().decode(OBJECTS.objectCodec().encode(WIRE.encode(msg), OBJECTS), OBJECTS));
    }

    private static UUID key(Catalog catalog, String template) {
        return catalog.routes().entrySet().stream().filter(e -> e.getValue().template().equals(template))
                .findFirst().orElseThrow().getKey();
    }

    private static Reply receipt(Request request, long version, DataObject result) {
        return new Reply(SESSION, request.requestId(), request.subscriptionId(), version, result);
    }

    private static void check(boolean test, String message) {
        if (!test) throw new AssertionError(message);
    }

    private static void code(DataObject result, Code expected) {
        check(result.get("code").orElseThrow().toJava(String.class).equals(expected.name()), expected + " / " + result.get("code").orElseThrow().toJava(String.class));
    }

    public static void main(String[] args) throws Exception {
        var backend = new BackendRegistryImpl(Side.CLIENT, OBJECTS, () -> Side.CLIENT,
                () -> { throw new AssertionError("客户端不能注入账号"); });
        try (var db = new DatabaseRegistryImpl()) {
            db.registerDatabaseMethod("local", () -> Local.class);
            db.registerDataHandle("local:only", Local::open);
            backend.attachLocal(db, new BlockableEventLoop<Runnable>("transport-test") {
                protected Runnable wrapRunnable(Runnable runnable) { return runnable; }
                protected boolean shouldRun(Runnable runnable) { return true; }
                protected Thread getRunningThread() { return Thread.currentThread(); }
            });
            backend.registerBackendMethod("local", new ModuleHandle<>(Local.class));
            for (var method : Local.class.getDeclaredMethods()) {
                var command = method.getAnnotation(Command.class);
                if (command != null) backend.registerDeclared(command.template(), "local", MethodHandles.lookup().unreflect(method));
            }
            backend.registerProxy(GET);
            backend.registerProxy(SET);
            backend.init(EMPTY);
            var peer = new Peer();
            var link = (CommandLink) backend.connect((Open)copy(OPEN), peer);
            var exports = peer.take(Catalog.class);
            check(exports.routes().size() == 4, "本地入口被导出");
            check(backend.connect(OPEN, peer) == link, "重复建立通道");
            code(backend.execute("query 1").toCompletableFuture().join(), Code.UNAVAILABLE);
            link.receive(copy(new Catalog(SESSION, 1, Map.of(QUERY, GET, SEND, SET, UUID.randomUUID(),
                    new CommandRoute("extra", "not registered", Side.CLIENT, Side.SERVER, false)))));
            check(link.state() == CommandChannel.State.READY && link.routes().size() == 2, "未过滤对端清单");
            outbound(backend, peer, link);
            inbound(backend, peer, link, exports);
            var old = backend.execute("query 1").toCompletableFuture();
            var sent = peer.take(Request.class);
            var next = backend.connect(new Open(UUID.randomUUID(), 2, 4), peer);
            code(old.join(), Code.UNAVAILABLE);
            check(link.state() == CommandChannel.State.CLOSED, "切号未关闭旧会话");
            next.receive(copy(receipt(sent, 0, RESULTS.success(EMPTY))));
            check(next.state() == CommandChannel.State.NEGOTIATING, "旧响应影响新会话");
            backend.saveOnRelease();
        }
        System.out.println("CommandTransportCheck OK: ordered replies, dirty race, duplicate requests, visibility, timeout, rollback");
    }

    private static void outbound(BackendRegistryImpl host, Peer peer, CommandLink link) {
        var first = host.execute("submit A").toCompletableFuture();
        var second = host.execute("submit B").toCompletableFuture();
        var a = peer.take(Request.class);
        var b = peer.take(Request.class);
        var ok = RESULTS.success(EMPTY.with("code", fromJava(OBJECTS, "BUSINESS")));
        link.receive(copy(new Reply(UUID.randomUUID(), a.requestId(), 0, 0, ok)));
        link.receive(copy(receipt(b, 0, ok)));
        check(!first.isDone() && second.join().get("data").orElseThrow().toJava(DataObject.class).get("code").orElseThrow().toJava(String.class).equals("BUSINESS"), "回执错投或重复包装");
        link.receive(copy(receipt(a, 0, RESULTS.error(Code.FORBIDDEN))));
        link.receive(copy(receipt(a, 0, ok)));
        code(first.join(), Code.FORBIDDEN);

        var count = new AtomicInteger();
        var dirty = new DirtyMarkTransfer(count::incrementAndGet);
        var initial = host.execute("query A", dirty).toCompletableFuture();
        var request = peer.take(Request.class);
        long sub = request.subscriptionId();
        check(sub == request.requestId(), "首次监听编号错误");
        link.receive(copy(new Dirty(SESSION, sub, 1)));
        check(!dirty.isDirty(), "回执前提前激活");
        link.receive(copy(receipt(request, 0, ok)));
        code(initial.join(), Code.SUCCESS);
        check(count.get() == 1 && dirty.markClean(), "漏掉首次查询期间发生的变化");
        var refresh = host.execute("query A", dirty).toCompletableFuture();
        var next = peer.take(Request.class);
        check(next.requestId() > sub && next.subscriptionId() == sub, "刷新未绑定原订阅");
        link.receive(copy(new Dirty(SESSION, sub, 2)));
        link.receive(copy(receipt(next, 2, ok)));
        code(refresh.join(), Code.SUCCESS);
        check(count.get() == 1 && !dirty.isDirty(), "重复交付已覆盖的变更");
        link.receive(copy(new Dirty(SESSION, sub, 3)));
        link.receive(copy(new Dirty(SESSION, sub, 3)));
        check(dirty.markClean() && count.get() == 2, "重复通知");
        host.unwatch(dirty);
        check(peer.take(Cancel.class).subscriptionId() == sub, "退订对象错误");
        link.receive(copy(new Dirty(SESSION, sub, 4)));
        check(!dirty.isDirty(), "退订后仍接收通知");

        var rejected = host.execute("query A", new DirtyMarkTransfer()).toCompletableFuture();
        var last = peer.take(Request.class);
        link.receive(copy(new Revoked(SESSION, last.subscriptionId(), Code.FORBIDDEN)));
        code(rejected.join(), Code.FORBIDDEN);
        var stale = host.execute("submit timed").toCompletableFuture();
        var timed = peer.take(Request.class);
        link.tick(System.nanoTime() + TimeUnit.SECONDS.toNanos(31));
        code(stale.join(), Code.UNAVAILABLE);
        link.receive(copy(receipt(timed, 0, ok)));
        check(peer.sent.isEmpty(), "超时自动重试");
    }

    private static void inbound(BackendRegistryImpl host, Peer peer, CommandLink link, Catalog exports) {
        var echo = key(exports, "in <key:string>");
        var call = new Request(SESSION, 1, echo, "in alpha", 0);
        link.receive(copy(call));
        link.receive(copy(call));
        for (int i = 0; i < 2; i++)
            check(peer.take(Reply.class).result().get("data").orElseThrow().toJava(DataObject.class).get("calls").orElseThrow().toJava(Long.class) == 1, "重发重复执行");
        try {
            link.receive(copy(new Request(SESSION, 1, echo, "in other", 0)));
            throw new AssertionError("同号异文未拒绝");
        } catch (IllegalArgumentException expected) {}
        link.receive(copy(new Request(SESSION, 2, echo, "in local", 0)));
        code(peer.take(Reply.class).result(), Code.COMMAND_DISABLED);
        link.receive(copy(new Request(SESSION, 3, echo, "in alpha", 3)));
        code(peer.take(Reply.class).result(), Code.FORBIDDEN);
        var pending = new Request(SESSION, 4, key(exports, "pending"), "pending", 0);
        link.receive(copy(pending));
        link.receive(copy(pending));
        check(peer.sent.isEmpty() && executed.get() == 2, "在途重复执行");
        future.complete(EMPTY);
        code(peer.take(Reply.class).result(), Code.SUCCESS);

        var change = key(exports, "protected <id>");
        link.receive(copy(new Request(SESSION, 5, change, "protected invalid", 0)));
        code(peer.take(Reply.class).result(), Code.INTERNAL);
        check(stored.committed().equals(EMPTY), "回执不能编码却已发布数据");
        var written = new Request(SESSION, 6, change, "protected initial", 0);
        link.receive(copy(written));
        var delivered = peer.take(Reply.class).result();
        code(delivered, Code.SUCCESS);
        check(delivered.get("data").orElseThrow().toJava(DataObject.class).get("reference").isEmpty(), "跨端回执泄漏本地引用");
        check(stored.committed().get("id").orElseThrow().toJava(String.class).equals("initial"), "正常结果未发布");
        allowed = false;
        link.receive(copy(written));
        code(peer.take(Reply.class).result(), Code.FORBIDDEN);
        allowed = true;
        link.receive(copy(written));
        code(peer.take(Reply.class).result(), Code.UNAVAILABLE);
        host.unregisterCommand("in <key:string>");
        link.receive(copy(new Request(SESSION, 7, echo, "in alpha", 0)));
        code(peer.take(Reply.class).result(), Code.COMMAND_DISABLED);
        check(executed.get() == 2, "执行次数不符");
        var large = new Request(SESSION, 8, key(exports, "large"), "large", 0);
        link.receive(copy(large));
        check(peer.take(Reply.class).result().get("data").orElseThrow().toJava(DataObject.class).get("large").orElseThrow().toJava(byte[].class).length > 4 * 1024 * 1024,
                "大于历史窗口的结果没有发送");
        link.receive(copy(large));
        code(peer.take(Reply.class).result(), Code.UNAVAILABLE);
    }
}

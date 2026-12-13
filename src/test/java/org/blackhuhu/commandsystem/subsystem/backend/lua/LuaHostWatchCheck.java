package org.blackhuhu.commandsystem.subsystem.backend.lua;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.sub_system.lua.LuaModule;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaFrame;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaApiHost;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaCallable;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaFunctionContainer;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaFunctionRegistry.Context;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.RunSide;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.RunThread;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.register_list.LuaApiHostRegister;
import org.blackhuhu.commandsystem.register_list.LuaApiHostRegister.Host;
import org.blackhuhu.commandsystem.subsystem.backend.command.BackendRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;
import org.objectweb.asm.Type;
import org.squiddev.cobalt.Constants;
import org.squiddev.cobalt.LuaValue;
import org.squiddev.cobalt.function.LibFunction;

import java.lang.annotation.ElementType;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** 不依赖 command 的普通宿主。测试线程控制每次异步返回，不靠定时猜测回调顺序。 */
final class LuaHostWatchCheck {
    private record Request(String key, UUID id, Thread thread, DirtyMarkTransfer mark, CompletableFuture<String> reply) {}
    private record Delivery(String value, UUID id, Thread thread) {}

    private interface Reader {
        @LuaCallable(runThread = RunThread.MINECRAFT)
        CompletionStage<String> read(Context caller, String key);

        @LuaCallable(runThread = RunThread.MINECRAFT)
        CompletionStage<String> read(Context caller, String key, DirtyMarkTransfer mark);
    }

    @LuaApiHost(prefix = "probe")
    private static final class Probe implements Reader {
        static Probe instance;
        final BlockingQueue<Request> requests = new LinkedBlockingQueue<>();
        final BlockingQueue<Delivery> deliveries = new LinkedBlockingQueue<>();

        Probe() {
            check(instance == null, "同一端重复创建了宿主");
            instance = this;
        }

        @Override public CompletionStage<String> read(Context caller, String key) {
            return read(caller, key, null);
        }

        @Override public CompletionStage<String> read(Context caller, String key, DirtyMarkTransfer mark) {
            var future = new CompletableFuture<String>();
            requests.add(new Request(key, caller.callId(), Thread.currentThread(), mark, future));
            return future;
        }

        @LuaCallable public CompletionStage<String> once(Context caller, String key) {
            return read(caller, key, null);
        }

        @LuaCallable public void report(Context caller, String value) {
            deliveries.add(new Delivery(value, caller.callId(), Thread.currentThread()));
        }

        @LuaCallable(name = "ready", factory = true, runSide = RunSide.CLIENT)
        public LuaFunctionContainer factory(LuaModule module) {
            check(module.side() == RunSide.CLIENT, "工厂取得错误的模块");
            return new LuaFunctionContainer() {
                @Override public String name() { return "ready"; }
                @Override public RunSide runSide() { return RunSide.CLIENT; }
                @Override public LuaValue luaFunction() { return LibFunction.createV((vm, args) -> Constants.TRUE); }
            };
        }

        Request request(String key) throws InterruptedException {
            Request next = requests.poll(5, TimeUnit.SECONDS);
            check(next != null && key.equals(next.key), "宿主请求顺序错误 " + key + " / " + next);
            return next;
        }

        UUID delivery(String expected, Thread main) throws InterruptedException {
            Delivery next = deliveries.poll(5, TimeUnit.SECONDS);
            check(next != null && expected.equals(next.value), "Lua 回调串号或丢失 " + expected + " / " + next);
            check(next.thread != main && next.thread != Thread.currentThread(), "在主线程或结果交付线程执行了回调");
            return next.id;
        }
    }

    @LuaApiHost(prefix = "probe")
    private static final class Other {
        Other() { throw new AssertionError("落选或其他端的宿主不应实例化"); }
        @LuaCallable public String read(String key) { return key; }
        @LuaCallable(runSide = RunSide.SERVER) public void remote() {}
    }

    @LuaApiHost(prefix = "probe")
    private static final class InvalidPair {
        @LuaCallable public void read(String key) {}
        @LuaCallable public void read(long key, DirtyMarkTransfer dirty) {}
    }

    static void run() throws Exception {
        var codec = DataObjectTypeRegister.builtins().create();
        var data = codec.builder().build();
        var backend = new BackendRegistryImpl(Side.CLIENT, codec, () -> Side.CLIENT, () -> {
            throw new AssertionError("通用宿主不应访问服务端数据库");
        });
        backend.init(data);
        Host winner = selectHost();
        Host lower = new Host(Other.class, "1.9", "other");
        try (var main = Executors.newSingleThreadExecutor();
             var module = new LuaModuleImpl(List.of(lower, winner), main)) {
            Thread minecraft = main.submit(Thread::currentThread).get(5, TimeUnit.SECONDS);
            module.init(data);
            module.bind(Side.CLIENT, backend);
            var functions = module.functions();
            check(functions.hasPrefix("probe") && functions.byPrefix("probe").size() == 4
                    && functions.snapshot().keySet().equals(Set.of("probe.read", "probe.once", "probe.ready", "probe.report")),
                    "重载未合并、别名未生效或其他端函数泄露");
            reject(() -> new LuaFunctionRegistryImpl(module, List.of(winner, new Host(Other.class, "1.10.0", "other"))));
            reject(() -> new LuaFunctionRegistryImpl(module, List.of(new Host(InvalidPair.class, "1", "test"))));
            reject(() -> functions.register("gui", functions.snapshot().get("probe.once")));
            try (var session = new LuaSession(module, null, null)) {
                exercise(session, Probe.instance, minecraft);
            }
        } finally {
            Probe.instance = null;
        }
    }

    private static Host selectHost() {
        var index = new LuaApiHostRegister();
        var annotation = Type.getType(LuaApiHost.class);
        // 两个不存在的类分别因物理端和整组版本筛选被排除，错误加载任一类都会失败。
        var missing = Type.getObjectType("absent/ClientHost");
        index.register(new ModFileScanData.AnnotationData(annotation, ElementType.TYPE, missing, "client",
                Map.of("clientOnly", true)), Dist.DEDICATED_SERVER, "other", "2");
        index.register(new ModFileScanData.AnnotationData(annotation, ElementType.TYPE, missing, "older",
                Map.of("key", "test")), Dist.DEDICATED_SERVER, "other", "1.9");
        index.register(new ModFileScanData.AnnotationData(annotation, ElementType.TYPE, Type.getType(Probe.class),
                "current", Map.of("key", "test")), Dist.DEDICATED_SERVER, "test", "1.10");
        var hosts = index.hosts(Side.SERVER);
        check(hosts.equals(List.of(new Host(Probe.class, "1.10", "test"))), "Lua 宿主选版错误");
        return hosts.getFirst();
    }

    private static void exercise(LuaSession session, Probe host, Thread main) throws Exception {
        LuaFrame single = session.run("assert(probe.ready() and probe.read('single') == 'value')");
        var request = host.request("single");
        check(request.mark == null && request.thread == main && single.callId().equals(request.id),
                "单次异步宿主丢失主线程或调用身份");
        request.reply.complete("value");
        done(single);

        var frame = session.run("""
                stop = probe.read("watch", function(value) probe.report("watch:" .. value) end)
                assert(type(stop) == "function")
                """);
        done(frame);
        var first = host.request("watch");
        check(first.thread == main && first.mark != null && first.id.equals(frame.callId()), "首次监听绑定错误");
        first.mark.markDirty();
        first.mark.markDirty();
        first.reply.complete("one");
        UUID callback = host.delivery("watch:one", main);
        var second = host.request("watch");
        check(second.thread == main && second.mark == first.mark && !second.mark.isDirty(), "刷新标记或线程错误");
        second.reply.complete("two");
        UUID next = host.delivery("watch:two", main);
        check(!callback.equals(next) && !frame.callId().equals(callback), "回调复用了旧帧");

        second.mark.markDirty();
        var late = host.request("watch");
        done(session.run("""
                stop()
                stop()
                cancel = probe.once("once", function(value) probe.report("once:" .. value) end)
                assert(type(cancel) == "function")
                """));
        var once = host.request("once");
        check(once.thread != main && once.mark == null, "无脏标记的方法被当作持续监听");
        late.mark.markDirty();
        late.reply.complete("late");
        once.reply.complete("only");
        host.delivery("once:only", main);
        done(session.run("cancel(); cancel(); probe.report('end')"));
        host.delivery("end", main);
        check(host.requests.isEmpty() && host.deliveries.isEmpty(), "退订后仍有请求或重复回调");
    }

    private static void done(LuaFrame frame) throws InterruptedException {
        check(frame.await(5, TimeUnit.SECONDS), "等待 Lua 帧超时");
        if (frame.state() != LuaFrame.State.DONE) throw new AssertionError("Lua 帧失败 " + frame.state(), frame.error());
    }

    private static void reject(Runnable action) {
        try { action.run(); }
        catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("应拒绝冲突或无效声明");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}

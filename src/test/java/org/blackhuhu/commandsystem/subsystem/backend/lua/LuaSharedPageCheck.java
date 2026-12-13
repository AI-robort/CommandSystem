package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.blackhuhu.commandsystem.api.sub_system.lua.lua_code_library.LuaCodeLibrary;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaEvent;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaFrame;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaInstance;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaRef;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaValueTable;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaApiHost;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaCallable;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_runtime.LuaRuntime;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_value.LuaValues;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.register_list.LuaApiHostRegister.Host;
import org.blackhuhu.commandsystem.subsystem.backend.command.BackendRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;
import org.squiddev.cobalt.Constants;
import org.squiddev.cobalt.LuaError;
import org.squiddev.cobalt.LuaTable;
import org.squiddev.cobalt.LuaThread;
import org.squiddev.cobalt.ValueFactory;
import org.squiddev.cobalt.function.LibFunction;

import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;

import static java.util.concurrent.TimeUnit.SECONDS;

/** 两个 Ref 共用同一份页面闭包，只有 Ref、版本和库的归属关系由测试夹具提供。 */
final class LuaSharedPageCheck {
    @LuaApiHost(prefix = "guard")
    private static final class Probe {
        private final AtomicInteger calls = new AtomicInteger();
        @LuaCallable public int touch() { return calls.incrementAndGet(); }
        @LuaCallable public CompletableFuture<String> pending() { return new CompletableFuture<>(); }
    }

    private static final String SOURCE = """
            local total = 0
            local retained = false
            local bag = { count = 0, child = { value = 0 } }
            local alias = bag.child
            return {
                compute = function(id, gate)
                    local v = id * 10
                    gate()
                    return v + id
                end,
                increment = function(witness)
                    local before = total
                    witness()
                    total = before + 1
                    bag.count = bag.count + 1
                    alias.value = alias.value + 1
                    return total
                end,
                fail = function()
                    total = total + 100
                    bag.count = -1
                    alias.value = -2
                    bag.child = { value = -3 }
                    error("expected rollback")
                end,
                retain = function(value)
                    total = total + 1
                    bag.count = bag.count + 1
                    alias.value = alias.value + 1
                    retained = value
                    return total
                end,
                callHost = function(host, caught)
                    total = total + 1
                    local ok = pcall(host)
                    if not ok then caught() end
                    bag.count = -1
                    return total
                end,
                inspect = function(expected)
                    assert(retained == (expected or false))
                    assert(total == bag.count and bag.child == alias and alias.value == total)
                    return total
                end
            }
            """;

    static void run() throws Exception {
        var codec = DataObjectTypeRegister.builtins().create();
        var backend = new BackendRegistryImpl(Side.CLIENT, codec, () -> Side.CLIENT,
                () -> { throw new AssertionError("共享页测试不访问账号"); });
        var data = codec.builder().build();
        backend.init(data);
        try (var module = new LuaModuleImpl(List.of(new Host(Probe.class, "1", "test")), null)) {
            module.init(data);
            module.bind(Side.CLIENT, backend);
            var page = new Page(module);
            try (var a = new LuaSession(module, page.ref(1), null);
                 var b = new LuaSession(module, page.ref(2), null)) {
                parallel(page, a, b);
                shared(page, a, b);
                rejected(page, a, b);
            }
            versions(page);
        } finally {
            backend.saveOnRelease();
        }
    }

    /** 在同一 Ref 挂起时发布新版。旧协程、已接收的队尾及随后提交的帧应分别接回原来的节点。 */
    private static void versions(Page page) throws Exception {
        var scheduler = page.module.executor();
        var selection = new Selection();
        try (var session = new LuaSession(page.module, page.ref(3, selection), null)) {
            var head = session.run("""
                    guard.pending(function() error('expired callback') end)
                    local before = route()
                    park()
                    return 10 * before + route()
                    """);
            check(selection.parked.await(5, SECONDS), "没有挂起旧版调用");
            var tail = session.run("return route()");
            scheduler.atBoundary(page.library, () -> selection.updated = true).toCompletableFuture().get(5, SECONDS);
            scheduler.beat(new Object());
            check(head.state() == LuaFrame.State.SUSPENDED && tail.state() == LuaFrame.State.QUEUED,
                    "替换版本取消了已接收的调用");
            var next = session.run("return route()");
            check(session.listeners.isEmpty(), "旧版监听未被释放");
            scheduler.onEvent(LuaEvent.of("publish", 1));
            check(result(head) == 11 && result(tail) == 1 && result(next) == 2, "版本切换改变了队列或已捕获的路由");

            selection.parked = new CountDownLatch(1);
            var last = session.run("park() return route()");
            check(selection.parked.await(5, SECONDS), "没有挂起关闭前的调用");
            selection.closing = true;
            scheduler.beat(new Object());
            try {
                session.run("return 0");
                throw new AssertionError("平滑关闭后仍接受新调用");
            } catch (IllegalStateException expected) {
                check(!last.isDone(), "平滑关闭打断了队首");
            }
            scheduler.onEvent(LuaEvent.of("publish", 2));
            check(result(last) == 2, "平滑关闭时未能执行完已接收的调用");
        }
    }

    private static final class Selection {
        volatile boolean updated, closing;
        volatile CountDownLatch parked = new CountDownLatch(1);
    }

    private static void rejected(Page page, LuaSession a, LuaSession b) throws InterruptedException {
        long before = result(a.run("return page.retain(page.compute)"));
        String inspect = "return page.inspect(page.compute)";
        check(result(b.run(inspect)) == before, "无法保存已发布的页面方法");
        for (String name : List.of("scriptTable", "valueTable", "valueTable.nested", "witness",
                "{ child = { fn = witness } }")) {
            var frame = b.run("return page.retain(" + name + ")");
            check(frame.await(5, SECONDS) && frame.state() == LuaFrame.State.FAILED, "共享上值保留了 " + name);
            check(result(a.run(inspect)) == before, "拒绝保存 " + name + " 后未完整回滚");
        }
        check(result(a.run("return guard.touch()")) == 1, "未装配测试宿主");
        var frame = b.run("return page.callHost(guard.touch, caught)");
        check(frame.await(5, SECONDS) && frame.state() == LuaFrame.State.FAILED && page.caught.get() == 1,
                "pcall 捕获宿主错误后仍应拒绝提交共享操作 " + frame.error());
        check(result(a.run(inspect)) == before, "遭拒的宿主调用未回滚共享写入");
        check(result(a.run("return guard.touch()")) == 2, "共享段执行了宿主副作用");
    }

    private static void parallel(Page page, LuaSession a, LuaSession b) throws Exception {
        String source = "return page.compute(tag, gate)";
        var first = a.run(source);
        var second = b.run(source);
        CompletableFuture<Integer> boundary;
        try {
            check(page.entered.await(5, SECONDS), "同页私有计算未能重叠");
            boundary = page.module.executor().atBoundary(page.library, page.active::get).toCompletableFuture();
            check(!boundary.isDone(), "活跃片段内提前执行了库操作");
        } finally {
            page.release.countDown();
        }
        check(boundary.get(5, SECONDS) == 0, "库操作与本库的活动片段重叠");
        check(result(first) == 11 && result(second) == 22 && page.workers.size() == 2, "同页 Ref 私有值串帧");
    }

    private static void shared(Page page, LuaSession a, LuaSession b) throws Exception {
        String increment = "return page.increment(witness)";
        var calls = new ArrayList<LuaFrame>();
        for (int i = 0; i < 64; i++) {
            calls.add(a.run(increment));
            calls.add(b.run(increment));
        }
        var seen = new HashSet<Long>();
        for (var call : calls) {
            long n = result(call);
            check(n > 0 && n <= calls.size() && seen.add(n), "共享上值计数重复或越界 " + n);
        }
        check(result(a.run("return page.inspect()")) == calls.size(), "共享上值丢写");
        var failed = b.run("return page.fail()");
        check(failed.await(5, SECONDS) && failed.state() == LuaFrame.State.FAILED
                && String.valueOf(failed.error()).contains("expected rollback"), "未命中预期回滚点 " + failed.error());
        check(result(a.run("return page.inspect()")) == calls.size(), "失败操作未恢复上值、嵌套表和别名");
        check(result(b.run(increment)) == calls.size() + 1, "回滚后无法继续更新");
        check(page.writers.size() == 1 && Collections.disjoint(page.writers, page.workers), "共享操作未由专用线程执行");
    }

    private static long result(LuaFrame frame) throws InterruptedException {
        check(frame.await(5, SECONDS) && frame.state() == LuaFrame.State.DONE,
                "共享页调用异常 " + frame.state() + " / " + frame.error());
        return ((Number) frame.result().toJava()).longValue();
    }

    private static final class Page {
        final LuaModuleImpl module;
        final LuaTable env, code;
        final LuaRuntime runtime = stub(LuaRuntime.class, this::lookup);
        final LuaCodeLibrary library = stub(LuaCodeLibrary.class, this::lookup);
        final LuaInstance instance = stub(LuaInstance.class, this::lookup);
        final LuaInstance.Version version = stub(LuaInstance.Version.class, this::lookup);
        final ThreadLocal<LuaValueTable> bound = new ThreadLocal<>();
        final Set<Thread> workers = ConcurrentHashMap.newKeySet(), writers = ConcurrentHashMap.newKeySet();
        final CountDownLatch entered = new CountDownLatch(2), release = new CountDownLatch(1);
        final AtomicInteger active = new AtomicInteger();
        final AtomicInteger caught = new AtomicInteger();

        Page(LuaModuleImpl module) throws LuaError {
            this.module = module;
            var kernel = module.kernel();
            env = kernel.environment();
            var chunk = kernel.createClosure(kernel.compile(SOURCE, "@shared.lua"), env);
            code = LuaThread.runMain(kernel.state(), chunk).first().checkTable();
        }

        LuaRef ref(int id) throws LuaError {
            return ref(id, new Selection());
        }

        LuaRef ref(int id, Selection selection) throws LuaError {
            var local = module.kernel().environment();
            var key = UUID.randomUUID();
            var next = stub(LuaInstance.Version.class, this::lookup);
            class Root {
                final LuaTable script = new LuaTable(), value = new LuaTable();
                final LuaValueTable node = stub(LuaValueTable.class, this::resolve);
                final LuaValueTable replacement = stub(LuaValueTable.class, this::resolve);
                final LuaRef owner = stub(LuaRef.class, this::resolve);

                Object resolve(String name, Object[] args) {
                    return switch (name) {
                        case "id" -> id;
                        case "refKey" -> key;
                        case "ownerRef" -> owner;
                        case "rootValue" -> selection.updated ? replacement : node;
                        case "version" -> selection.updated ? next : version;
                        case "env" -> local;
                        case "valueTable" -> value;
                        case "scriptTable" -> script;
                        case "isClosing" -> selection.closing;
                        case "isClosed", "isDestroyed" -> false;
                        default -> lookup(name, args);
                    };
                }
            }
            var root = new Root();
            root.value.rawset("nested", new LuaTable());
            local.rawset("tag", ValueFactory.valueOf(id));
            local.rawset("page", code);
            local.rawset("park", LibFunction.createV((vm, args) -> {
                var executor = module.executor();
                executor.suspend(executor.currentFrame(), "publish");
                selection.parked.countDown();
                return Constants.NONE;
            }));
            local.rawset("route", LibFunction.createV((vm, args) -> {
                var frame = module.executor().currentFrame();
                if (frame.currentValueTable() != bound.get()) throw LuaValues.utf8Error("值节点没有绑定");
                if (frame.version() == version && bound.get() == root.node) return ValueFactory.valueOf(1);
                if (frame.version() == next && bound.get() == root.replacement) return ValueFactory.valueOf(2);
                throw LuaValues.utf8Error("版本和值树不匹配");
            }));
            local.rawset("scriptTable", root.node.scriptTable());
            local.rawset("valueTable", root.node.valueTable());
            local.rawset("caught", LibFunction.createV((vm, args) -> {
                verify(root.node, true);
                caught.incrementAndGet();
                return Constants.NONE;
            }));
            local.rawset("gate", LibFunction.createV((vm, args) -> {
                verify(root.node, false);
                workers.add(Thread.currentThread());
                active.incrementAndGet();
                entered.countDown();
                try {
                    if (!release.await(5, SECONDS)) throw LuaValues.utf8Error("同页屏障超时");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw LuaValues.utf8Error("同页屏障被中断");
                } finally {
                    active.decrementAndGet();
                }
                verify(root.node, false);
                return Constants.NONE;
            }));
            local.rawset("witness", LibFunction.createV((vm, args) -> {
                verify(root.node, true);
                writers.add(Thread.currentThread());
                return Constants.NONE;
            }));
            return root.owner;
        }

        private void verify(LuaValueTable node, boolean serial) throws LuaError {
            var frame = module.executor().currentFrame();
            if (frame == null || frame.ownerRef() != node.ownerRef() || frame.version() != version
                    || frame.currentValueTable() != node || bound.get() != node || (frame.atomicDepth() > 0) != serial)
                throw LuaValues.utf8Error("同页执行的 Ref、版本、值节点或原子区间异常");
        }

        private Object lookup(String name, Object[] args) {
            return switch (name) {
                case "module" -> module;
                case "runtime" -> runtime;
                case "library" -> library;
                case "instance", "rootInstance" -> instance;
                case "version" -> version;
                case "env" -> env;
                case "codeTable" -> code;
                case "instances", "children" -> Map.of();
                case "bind" -> { bound.set((LuaValueTable) args[0]); yield null; }
                case "unbind" -> { bound.remove(); yield null; }
                case "boundValue" -> bound.get();
                default -> throw new AssertionError("未预期的页面操作 " + name);
            };
        }
    }

    private static <T> T stub(Class<T> type, BiFunction<String, Object[], Object> lookup) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (self, method, args) -> switch (method.getName()) {
                    case "hashCode" -> System.identityHashCode(self);
                    case "equals" -> self == args[0];
                    case "toString" -> type.getSimpleName() + "@" + System.identityHashCode(self);
                    default -> lookup.apply(method.getName(), args);
                }));
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}

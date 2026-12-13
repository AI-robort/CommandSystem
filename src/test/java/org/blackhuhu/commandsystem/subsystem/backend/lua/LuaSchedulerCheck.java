package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.api.sub_system.lua.LuaModule;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaEvent;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaFrame;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaApiHost;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaCallable;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaFunctionContainer;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaFunctionRegistry.Context;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.RunSide;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_value.LuaValues;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.register_list.LuaApiHostRegister.Host;
import org.blackhuhu.commandsystem.subsystem.backend.command.BackendRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;
import org.squiddev.cobalt.LuaThread;
import org.squiddev.cobalt.LuaValue;
import org.squiddev.cobalt.function.LibFunction;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaFrame.State.*;

/** 两个会话共用同一端的 Cobalt 实例。仅测试宿主使用有界阻塞屏障。 */
public final class LuaSchedulerCheck {
    private LuaSchedulerCheck() {}

    private record Request(String key, UUID id, LuaThread coroutine, CompletableFuture<String> reply) {}
    private record Timer(UUID id, long ticks, CompletableFuture<Void> result) {}
    private record WatchTimer(LuaFrame reader, DirtyMarkTransfer mark, CompletableFuture<Void> delay) {}
    private record Delivery(UUID id, String history) {}

    /** 让测试准确观察宿主已登记唤醒键、当前协程尚未 yield 的位置。 */
    private static final class Reply<T> extends CompletableFuture<T> {
        private final Consumer<CompletableFuture<T>> onRegister;

        Reply(Consumer<CompletableFuture<T>> onRegister) { this.onRegister = onRegister; }

        @Override public CompletableFuture<T> whenComplete(BiConsumer<? super T, ? super Throwable> action) {
            var next = super.whenComplete(action);
            onRegister.accept(this);
            return next;
        }
    }

    @LuaApiHost(prefix = "schedule")
    private static final class Probe implements LuaFunctionContainer {
        private final CyclicBarrier pair = new CyclicBarrier(2);
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch spinning = new CountDownLatch(1);
        private final CountDownLatch enrolled = new CountDownLatch(2);
        private final CountDownLatch atomicLoop = new CountDownLatch(1);
        private final Set<Thread> workers = ConcurrentHashMap.newKeySet();
        private final Set<LuaThread> coroutines = ConcurrentHashMap.newKeySet();
        private final BlockingQueue<Request> requests = new LinkedBlockingQueue<>();
        private final BlockingQueue<Timer> timers = new LinkedBlockingQueue<>();
        private final BlockingQueue<WatchTimer> watches = new LinkedBlockingQueue<>();
        private final BlockingQueue<Delivery> deliveries = new LinkedBlockingQueue<>();
        private final AtomicInteger reads = new AtomicInteger();
        private LuaModuleImpl module;

        @LuaCallable(factory = true)
        public LuaFunctionContainer meet(LuaModule owner) {
            module = (LuaModuleImpl) owner;
            return this;
        }

        @Override public String name() { return "meet"; }

        /** 模拟直接管理帧的宿主。片段归还时才结算 nanos，可以区分同线程重入和连续执行。 */
        @LuaCallable(factory = true)
        public LuaFunctionContainer control(LuaModule owner) {
            return new LuaFunctionContainer() {
                @Override public String name() { return "control"; }
                @Override public RunSide runSide() { return RunSide.BOTH; }
                @Override public LuaValue luaFunction() {
                    return LibFunction.createV((vm, args) -> {
                        var executor = owner.executor();
                        var frame = (LuaCall) executor.currentFrame();
                        switch (args.first().toString()) {
                            case "enter" -> frame.beginAtomic();
                            case "leave" -> frame.endAtomic();
                            case "alarm" -> LuaSlice.active(vm).interruptForResume().run();
                            case "listen" -> {
                                executor.suspend(frame, "shared", "other");
                                enrolled.countDown();
                            }
                            case "answer" -> { return LuaValues.toValue(frame.wakeEvent().snapshot()); }
                            case "timer" -> executor.schedule(frame, 0);
                            case "timed" -> { return LuaValues.toValue(frame.wakeEvent().key()); }
                            case "spin" -> atomicLoop.countDown();
                            case "elapsed" -> {}
                            default -> throw new AssertionError("未知的测试操作");
                        }
                        return LuaValues.toValue(frame.nanos);
                    });
                }
            };
        }
        @Override public RunSide runSide() { return RunSide.BOTH; }
        @Override public LuaValue luaFunction() {
            return LibFunction.createV((vm, args) -> {
                var frame = module.executor().currentFrame();
                var coroutine = vm.getCurrentThread();
                if (vm != module.kernel().state() || frame == null || !frame.context().isActive()
                        || coroutine == vm.getMainThread()) throw LuaValues.utf8Error("工作线程没有绑定本帧的协程");
                workers.add(Thread.currentThread());
                coroutines.add(coroutine);
                entered.countDown();
                try {
                    pair.await(5, SECONDS);
                } catch (Exception failure) {
                    throw LuaValues.utf8Error("两个会话未能同时进入宿主 " + failure);
                }
                if (module.executor().currentFrame() != frame || vm.getCurrentThread() != coroutine) {
                    throw LuaValues.utf8Error("并行执行期间帧或协程被覆盖");
                }
                return LuaValues.toValue(frame.callId().toString());
            });
        }

        @LuaCallable public CompletionStage<String> pause(Context caller, String key) {
            var coroutine = module.kernel().state().getCurrentThread();
            return new Reply<>(reply -> requests.add(new Request(key, caller.callId(), coroutine, reply)));
        }

        @LuaCallable public CompletionStage<String> early(String value) {
            var frame = module.executor().currentFrame();
            return new Reply<>(reply -> {
                check(frame == module.executor().currentFrame() && frame.state() == SUSPENDED,
                        "提前回执没有命中挂起登记");
                if (value.equals("fail")) reply.completeExceptionally(new IllegalStateException("early error"));
                else reply.complete(value);
                check(frame == module.executor().currentFrame() && frame.state() == SUSPENDED,
                        "回执在 yield 前重入了原协程");
            });
        }

        @LuaCallable public CompletionStage<Void> delay(Context caller, long ticks) {
            var result = module.executor().delay(ticks).toCompletableFuture();
            check(!result.isDone(), "延迟在当前执行片段内同步完成");
            if (ticks == 0) return result;
            return new Reply<>(reply -> {
                result.whenComplete((value, failure) -> {
                    if (failure == null) reply.complete(value);
                    else reply.completeExceptionally(failure);
                });
                timers.add(new Timer(caller.callId(), ticks, result));
            });
        }

        @LuaCallable public void started() { spinning.countDown(); }

        @LuaCallable public CompletionStage<String> later(String prefix, DirtyMarkTransfer mark) {
            int index = reads.incrementAndGet();
            var delay = module.executor().delay(1).toCompletableFuture();
            watches.add(new WatchTimer(module.executor().currentFrame(), mark, delay));
            return delay.thenApply(ignored -> prefix + index);
        }

        @LuaCallable public void applied(Context caller, String history) {
            deliveries.add(new Delivery(caller.callId(), history));
        }

        Request suspended(LuaFrame frame, String key) throws InterruptedException {
            Request request = requests.poll(5, SECONDS);
            check(request != null && request.key.equals(key) && request.id.equals(frame.callId()), "等待请求串帧 " + key);
            check(frame.state() == SUSPENDED, "帧未挂起 " + key + " / " + frame.state());
            return request;
        }

        CompletableFuture<Void> timer(LuaFrame frame, long ticks) throws InterruptedException {
            var timer = timers.poll(5, SECONDS);
            check(timer != null && timer.id.equals(frame.callId()) && timer.ticks == ticks && frame.state() == SUSPENDED,
                    "游戏刻等待登记错误 " + ticks + " / " + frame.state());
            return timer.result;
        }
    }

    public static void main(String[] args) throws Exception {
        run();
        System.out.println("LuaSchedulerCheck OK");
    }

    public static void run() throws Exception {
        var codec = DataObjectTypeRegister.builtins().create();
        var backend = new BackendRegistryImpl(Side.CLIENT, codec, () -> Side.CLIENT,
                () -> { throw new AssertionError("调度测试不访问账号"); });
        var data = codec.builder().build();
        backend.init(data);
        try (var module = new LuaModuleImpl(List.of(new Host(Probe.class, "1", "test")), null)) {
            module.init(data);
            module.bind(Side.CLIENT, backend);
            var probe = (Probe) module.functions().snapshot().get("schedule.meet");
            check(module.executor().workerCount() >= 2, "缺少并行工作线程");
            try (var a = new LuaSession(module, null, null); var b = new LuaSession(module, null, null)) {
                parallel(probe, a, b);
                atomicSections(probe, a, b);
                wakeups(probe, a, b);
                earlyReplies(a);
                delays(probe, a, b);
                delayedCallbacks(probe, a);
                cancellation(probe, a, b);
                check(probe.requests.isEmpty() && probe.timers.isEmpty() && module.executor().currentFrame() == null,
                        "残留等待或帧绑定");
            }
        } finally {
            backend.saveOnRelease();
        }
        capacity(data);
    }

    /** 只替代模块查找和账号快照。所有会话、协程和等待都由服务端执行器实际创建。 */
    private static void capacity(DataObject empty) throws Exception {
        var frames = new ArrayList<LuaFrame>();
        var replies = new ArrayList<CompletableFuture<String>>();
        try (var module = new LuaModuleImpl(List.of(new Host(Probe.class, "1", "test")), null)) {
            var backend = (BackendRegistry) Proxy.newProxyInstance(BackendRegistry.class.getClassLoader(),
                    new Class<?>[]{BackendRegistry.class}, (self, method, args) -> {
                        if (method.getName().equals("get") && LuaModule.KEY.equals(args[0]) && args[1] == LuaModule.class) {
                            return Optional.of(module);
                        }
                        throw new AssertionError("未预期的后端调用 " + method);
                    });
            module.init(empty);
            module.bind(Side.SERVER, backend);
            var probe = (Probe) module.functions().snapshot().get("schedule.meet");
            var first = empty.with(ServerDatabaseRegistry.ACCOUNT_ID, UUID.randomUUID());
            var second = empty.with(ServerDatabaseRegistry.ACCOUNT_ID, UUID.randomUUID());
            var account = accountView(first);
            for (int i = 0; i < 992; i++) {
                var frame = LuaSession.forAccount(backend, null, account, () -> true).run("return schedule.pause('full')");
                frames.add(frame);
                replies.add(probe.suspended(frame, "full").reply);
            }
            check(frames.stream().allMatch(frame -> frame.state() == SUSPENDED), "未同时保留 992 个挂起现场");

            // 同一账号换一个授权视图也不能绕过限额。两个新会话分别占据各自的队首。
            var next = LuaSession.forAccount(backend, null, accountView(first), () -> true).run("return schedule.pause('next')");
            var queued = LuaSession.forAccount(backend, null, account, () -> true).run("return 'unexpected'");
            frames.add(next);
            frames.add(queued);
            check(next.state() == QUEUED && queued.state() == QUEUED, "单个账号占用了其他账号的预留现场");
            try (var other = LuaSession.forAccount(backend, null, accountView(second), () -> true)) {
                done(other.run("return 'other account'"), "other account");
            }
            check(next.state() == QUEUED && queued.state() == QUEUED, "其他账号退出错误地释放了本账号的配额");
            cancel(frames.getFirst());
            replies.add(probe.suspended(next, "next").reply);
            check(queued.state() == QUEUED && probe.requests.isEmpty(), "取消一个现场后没有按队首只放行一帧");
            // 刻意保留其余挂起帧及排队帧，由模块关闭统一收回。
        }
        long deadline = System.nanoTime() + SECONDS.toNanos(8);
        for (var frame : frames) {
            check(frame.await(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS)
                    && frame.state() == CANCELLED, "服务端关闭后仍有未取消帧 " + frame.state());
        }
        replies.forEach(reply -> reply.complete("late"));
        check(frames.stream().allMatch(frame -> frame.state() == CANCELLED), "模块关闭后迟到回执复活了旧帧");
    }

    private static ServerDatabaseRegistry accountView(DataObject account) {
        return (ServerDatabaseRegistry) Proxy.newProxyInstance(ServerDatabaseRegistry.class.getClassLoader(),
                new Class<?>[]{ServerDatabaseRegistry.class}, (self, method, args) -> {
                    if (method.getName().equals("account") && method.getParameterCount() == 0) return account;
                    throw new AssertionError("未预期的账号操作 " + method);
                });
    }

    private static void earlyReplies(LuaSession session) throws InterruptedException {
        done(session.run("""
                for i=1,32 do
                    local expected = tostring(i)
                    assert(schedule.early(expected) == expected)
                end
                local ok, err = pcall(schedule.early, 'fail')
                assert(not ok and string.find(err, 'early error'))
                return schedule.early('recovered')
                """), "recovered");
    }

    private static void delays(Probe probe, LuaSession a, LuaSession b) throws Exception {
        var executor = probe.module.executor();
        Object before = executor.currentPulse();
        done(a.run("for i=1,64 do schedule.delay(0) end return tag"), "a12");
        check(executor.currentPulse() == before, "零刻让出不应推进心跳");

        var head = a.run("schedule.delay(2) arrived=true return tag");
        var timer = probe.timer(head, 2);
        var tail = a.run("assert(arrived) return tag");
        var other = b.run("schedule.delay(1) return tag");
        probe.timer(other, 1);
        record Pulse(int number) {}
        var first = new Pulse(1);
        executor.beat(first);
        done(other, "b");
        executor.beat(first);
        drain(executor);
        check(executor.currentPulse() == first && !timer.isDone()
                && head.state() == SUSPENDED && tail.state() == QUEUED, "同一心跳重复推进或越过队首");
        var second = new Pulse(1);
        executor.beat(second);
        done(head, "a12");
        done(tail, "a12");
        check(executor.currentPulse() == second, "值相同但身份不同的心跳被合并");

        var cancelled = a.run("schedule.delay(1) poison=true");
        var pending = probe.timer(cancelled, 1);
        cancel(cancelled);
        try {
            pending.get(5, SECONDS);
            throw new AssertionError("已取消帧的定时器仍成功完成");
        } catch (CancellationException expected) {
            check(pending.isCancelled(), "游戏刻等待未撤销");
        }
        var next = a.run("schedule.delay(1) assert(not poison) return tag");
        probe.timer(next, 1);
        executor.beat(new Pulse(2));
        done(next, "a12");
        check(cancelled.state() == CANCELLED, "后续心跳复活已取消帧");
    }

    private static void drain(LuaExecutorImpl executor) throws InterruptedException {
        var drained = new CountDownLatch(1);
        executor.post(drained::countDown);
        check(drained.await(5, SECONDS), "串行队列未交付先前任务");
    }

    /** 监听首次读取和置脏刷新各自的发起帧都应先结束，定时回执随后由独立回调帧交付。 */
    private static void delayedCallbacks(Probe probe, LuaSession session) throws InterruptedException {
        var executor = probe.module.executor();
        var initial = session.run("""
                history = ''
                stopWatch = schedule.later('v', function(value)
                    history = history .. (value or 'failed')
                    schedule.applied(history)
                end)
                assert(type(stopWatch) == 'function')
                return history
                """);
        done(initial, "");
        DirtyMarkTransfer mark = null;
        String history = "";
        for (int i = 1; i <= 2; i++) {
            if (mark != null) mark.markDirty();
            var watch = probe.watches.poll(5, SECONDS);
            check(watch != null && watch.reader.await(5, SECONDS) && watch.reader.state() == DONE,
                    "监听读取不应占住发起帧 " + i);
            if (i == 1) {
                check(watch.reader == initial && watch.mark != null, "首次读取没有绑定发起帧和独立标记");
                mark = watch.mark;
            } else {
                check(watch.reader != initial && watch.mark == mark && !mark.isDirty(), "刷新未复用原监听标记");
            }
            drain(executor);
            check(!watch.delay.isDone() && probe.deliveries.isEmpty(), "发起帧结束后定时器失效或提前交付 " + i);
            done(session.run("return history"), history);
            executor.beat(new Object());
            var delivery = probe.deliveries.poll(5, SECONDS);
            history += "v" + i;
            check(delivery != null && history.equals(delivery.history) && !watch.reader.callId().equals(delivery.id),
                    "下一刻未独立交付监听回执 " + i + " / " + delivery);
        }
        // 第三次读取已登记，尚未到下一刻。退订应直接撤销定时器，不再交付结果。
        mark.markDirty();
        var pending = probe.watches.poll(5, SECONDS);
        check(pending != null && pending.mark == mark && pending.reader.await(5, SECONDS)
                && pending.reader.state() == DONE && !pending.delay.isDone(), "退订前没有在途的刷新定时器");
        done(session.run("stopWatch() stopWatch() return history"), history);
        drain(executor);
        check(pending.delay.isCancelled(), "退订没有取消在途的游戏刻等待");
        mark.markDirty();
        drain(executor);
        executor.beat(new Object());
        done(session.run("return history"), history);
        check(probe.reads.get() == 3 && probe.watches.isEmpty() && probe.deliveries.isEmpty()
                && session.listeners.isEmpty(), "退订后仍在读取或交付定时回执");
    }

    private static void parallel(Probe probe, LuaSession a, LuaSession b) throws Exception {
        var first = a.run("tag='a' local id=schedule.meet() assert(tag=='a') finished=true return id");
        check(probe.entered.await(5, SECONDS), "第一帧未进入屏障");
        var tail = a.run("assert(finished) return tag");
        var second = b.run("tag='b' local id=schedule.meet() assert(tag=='b') return id");
        done(first, first.callId().toString());
        done(second, second.callId().toString());
        done(tail, "a");
        check(probe.workers.size() == 2 && probe.coroutines.size() == 2 && !first.callId().equals(second.callId()),
                "两个调用未独占不同工作线程、协程和帧");
    }

    private static void atomicSections(Probe probe, LuaSession a, LuaSession b) throws Exception {
        done(a.run("""
                local ctl = schedule.control
                local start = ctl('enter')
                assert(ctl('enter') == start)
                ctl('alarm')
                assert(ctl('leave') == start)
                local n = 0
                for i = 1, 50000 do n = n + 1 end
                assert(n == 50000 and ctl('leave') == start)
                assert(ctl('elapsed') > start)
                return 'atomic'
                """), "atomic");

        // 先到的广播不能被未来等待者收到。命中任一键就必须同时注销另一键。
        var executor = probe.module.executor();
        executor.onEvent(new LuaEvent("shared", "stale", 1));
        String source = """
                local ctl = schedule.control
                local start = ctl('enter')
                ctl('listen')
                assert(ctl('leave') == start)
                local value = ctl('answer')
                ctl('timer')
                assert(type(ctl('timed')) == 'string')
                return value
                """;
        var first = a.run(source);
        var second = b.run(source);
        check(probe.enrolled.await(5, SECONDS), "原子区间未能登记多键等待");
        executor.onEvent(new LuaEvent("shared", "hit", 2));
        executor.onEvent(new LuaEvent("other", "duplicate", 3));
        done(first, "hit");
        done(second, "hit");
        var spin = a.run("schedule.control('enter') schedule.control('spin') while true do end");
        check(probe.atomicLoop.await(5, SECONDS), "未进入原子区间");
        cancel(spin);
        done(a.run("return tag"), "a");
    }

    private static void wakeups(Probe probe, LuaSession a, LuaSession b) throws Exception {
        var first = a.run("""
                local first = schedule.pause('a1')
                tag = tag .. first .. schedule.pause('a2')
                return tag
                """);
        var a1 = probe.suspended(first, "a1");
        var tail = a.run("return tag");
        var second = b.run("return tag .. schedule.pause('b')");
        var other = probe.suspended(second, "b");
        other.reply.complete("!");
        done(second, "b!");
        check(first.state() == SUSPENDED && tail.state() == QUEUED, "跨会话误唤醒或同会话越过队首");
        a1.reply.complete("1");
        var a2 = probe.suspended(first, "a2");
        check(a2.coroutine == a1.coroutine && a2.coroutine != other.coroutine && tail.state() == QUEUED,
                "连续挂起丢失原协程或错误放行队尾");
        a2.reply.complete("2");
        done(first, "a12");
        done(tail, "a12");
    }

    private static void cancellation(Probe probe, LuaSession a, LuaSession b) throws Exception {
        var old = a.run("schedule.pause('old') poison=true");
        var late = probe.suspended(old, "old");
        var tail = a.run("poison=true");
        var other = b.run("return schedule.pause('other')");
        var survivor = probe.suspended(other, "other");
        cancel(tail);
        cancel(old);
        var replacement = a.run("local v=schedule.pause('new') assert(not poison) return v");
        var fresh = probe.suspended(replacement, "new");
        late.reply.complete("stale");
        survivor.reply.complete("survived");
        done(other, "survived");
        check(replacement.state() == SUSPENDED && old.state() == CANCELLED, "迟到回包误唤醒或复活旧帧");
        fresh.reply.complete("current");
        done(replacement, "current");

        var spin = a.run("schedule.started() while true do end");
        check(probe.spinning.await(5, SECONDS), "未进入运行态取消测试");
        var peer = b.run("return tag");
        cancel(spin);
        done(peer, "b");
        done(a.run("assert(not poison) return tag"), "a12");
    }

    private static void cancel(LuaFrame frame) throws InterruptedException {
        frame.kill();
        frame.kill();
        check(frame.await(5, SECONDS) && frame.state() == CANCELLED, "定向取消失败 " + frame.state());
    }

    private static void done(LuaFrame frame, String expected) throws InterruptedException {
        if (!frame.await(8, SECONDS) || frame.state() != DONE) {
            throw new AssertionError("Lua 调度失败 " + frame.state(), frame.error());
        }
        check(expected.equals(frame.result().toJava()), "帧结果不匹配 " + frame.result() + " / " + expected);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}

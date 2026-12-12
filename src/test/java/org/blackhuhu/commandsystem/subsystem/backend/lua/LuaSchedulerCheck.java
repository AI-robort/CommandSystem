package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.blackhuhu.commandsystem.api.backend.lua.LuaCallable;
import org.blackhuhu.commandsystem.api.backend.lua.LuaExecutor;
import org.blackhuhu.commandsystem.api.backend.lua.LuaKernel;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaCodeLibrary;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaRef;
import org.blackhuhu.commandsystem.util.Side;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.blackhuhu.commandsystem.api.backend.lua.LuaExecutor.State;

/** 由带 Mixin 的 LuaRuntimeCheck 调用。两个真实 Cobalt 协程须同时进入同一 Java 宿主。 */
public final class LuaSchedulerCheck {
    private LuaSchedulerCheck() {}

    public static void run(LuaKernel kernel, LuaCodeLibrary library, Path root) throws Exception {
        Files.writeString(root.resolve("scheduler.lua"), """
                local total = 0
                function parallel() scheduling.meet() end
                function add()
                    total = total + 1
                    scheduling.rejoined()
                end
                function inspect()
                    assert(total == 64)
                    scheduling.shared()
                end
                function sleep()
                    scheduling.mark()
                    flow.sleep(2)
                    scheduling.mark()
                end
                function ping() scheduling.mark() end
                function yieldOften()
                    local n = 0
                    for i=1,1024 do flow.sleep(0) n = n + 1 end
                    assert(n == 1024)
                end
                function spin() while true do end end
                function waitHost()
                    scheduling.waiting()
                    flow.sleep(0)
                    scheduling.mark()
                end
                function catchError()
                    local ok = pcall(scheduling.waiting)
                    assert(not ok)
                end
                """);

        var executor = kernel.executor();
        var hosts = kernel.functions();
        var barrier = new CyclicBarrier(2);
        var threads = ConcurrentHashMap.<Thread>newKeySet();
        var rejoined = new CopyOnWriteArrayList<Thread>();
        var shared = new CopyOnWriteArrayList<Thread>();
        var order = new CopyOnWriteArrayList<UUID>();
        var reply = new AtomicReference<CompletableFuture<List<DataValue>>>();
        hosts.register("scheduling", "meet", Side.COMMON, LuaCallable.RunThread.LUA, (context, arguments) -> {
            var frame = executor.currentFrame().orElseThrow();
            check(frame.invocation().callId().equals(context.callId()), "帧与宿主的调用标识不一致");
            check(executor.currentNode().orElseThrow().ownerRef() == context.ref().orElseThrow(), "工作线程串用了 Ref");
            threads.add(Thread.currentThread());
            try {
                // 测试专用屏障。若两帧误走单线程，第一帧必然超时，不能以依次完成冒充并行。
                barrier.await(5, TimeUnit.SECONDS);
            } catch (Exception failure) {
                return CompletableFuture.failedFuture(failure);
            }
            return CompletableFuture.completedFuture(List.of());
        });
        hosts.register("scheduling", "mark", Side.COMMON, LuaCallable.RunThread.LUA, (context, arguments) -> {
            order.add(context.callId());
            return CompletableFuture.completedFuture(List.of());
        });
        hosts.register("scheduling", "waiting", Side.COMMON, LuaCallable.RunThread.LUA,
                (context, arguments) -> reply.get());
        hosts.register("scheduling", "rejoined", Side.COMMON, LuaCallable.RunThread.LUA, (context, arguments) -> {
            rejoined.add(Thread.currentThread());
            return CompletableFuture.completedFuture(List.of());
        });
        hosts.register("scheduling", "shared", Side.COMMON, LuaCallable.RunThread.LUA,
                LuaFunctionRegistryImpl.serialSafe((context, arguments) -> {
                    shared.add(Thread.currentThread());
                    return CompletableFuture.completedFuture(List.of());
                }));

        try (var first = library.instantiate("scheduler.lua"); var second = library.instantiate("scheduler.lua")) {
            // 第一帧已进入宿主时，第二帧仍应能在同一库内完成提交。
            var pair = List.of(first.call("parallel"), second.call("parallel"));
            for (var frame : pair) done(executor, frame);
            check(threads.size() == 2, "不同 Ref 没有并行执行");
            check(executor.currentFrame().isEmpty() && executor.currentNode().isEmpty(), "非执行线程泄露了 Lua 现场");

            // 同一代码页的顶层 local 要串行累加。直接加常量后后续不再读写该变量，应切回工作池。
            var batch = executor.atBoundary(library, () -> {
                var frames = new ArrayList<LuaRef.Frame>();
                for (int i = 0; i < 32; i++) {
                    frames.add(first.call("add"));
                    frames.add(second.call("add"));
                }
                return frames;
            }).toCompletableFuture().get(10, TimeUnit.SECONDS);
            for (var frame : batch) done(executor, frame);
            done(executor, first.call("inspect"));
            done(executor, second.call("inspect"));
            check(shared.size() == 2 && shared.getFirst() == shared.getLast(), "共享数据没有经同一串行线程访问");
            check(!threads.contains(shared.getFirst()) && rejoined.size() == 64 && !rejoined.contains(shared.getFirst()),
                    "简单共享写入后没有切回工作池");

            var sleeper = first.call("sleep");
            suspended(executor, sleeper);
            var next = first.call("ping");
            var before = sleeper.invocation().callId();
            executor.tick();
            check(executor.state(sleeper) == State.SUSPENDED && executor.state(next) == State.QUEUED,
                    "定时等待提前恢复或同 Ref 后续调用越过队首");
            executor.tick();
            done(executor, sleeper);
            done(executor, next);
            check(order.equals(List.of(before, before, next.invocation().callId())), "等待恢复后同 Ref 调用次序错误");

            var stale = new CompletableFuture<List<DataValue>>();
            reply.set(stale);
            var waiting = first.call("waitHost");
            suspended(executor, waiting);
            var queued = first.call("ping");
            check(executor.cancel(queued) && !executor.cancel(queued), "排队帧重复取消");
            cancelled(executor, queued);
            check(executor.cancelFrames(first) == 1, "挂起帧取消数量错误");
            cancelled(executor, waiting);

            reply.set(new CompletableFuture<>());
            var resumed = first.call("waitHost");
            suspended(executor, resumed);
            stale.completeExceptionally(new AssertionError("过期回包不能唤醒新帧"));
            reply.get().complete(List.of());
            done(executor, resumed);
            check(order.size() == 4 && order.getLast().equals(resumed.invocation().callId()), "取消后仍有旧帧执行");

            reply.set(new CompletableFuture<>());
            var caught = first.call("catchError");
            suspended(executor, caught);
            reply.get().completeExceptionally(new IllegalStateException("异步宿主失败"));
            done(executor, caught);

            // 真实挂起不应耗尽计算预算，纯计算即使被抢占过多次也必须最终退出。
            done(executor, first.call("yieldOften"));
            var spin = first.call("spin");
            try {
                spin.results().toCompletableFuture().get(10, TimeUnit.SECONDS);
                throw new AssertionError("死循环未触发累计执行限额");
            } catch (ExecutionException failure) {
                check(executor.state(spin) == State.FAILED && failure.getCause().getMessage().contains("累计执行限额"),
                        "死循环未按累计预算停止 " + failure);
            }
            done(executor, first.call("ping"));
        } finally {
            hosts.unregister("scheduling", "meet");
            hosts.unregister("scheduling", "mark");
            hosts.unregister("scheduling", "waiting");
            hosts.unregister("scheduling", "rejoined");
            hosts.unregister("scheduling", "shared");
        }
    }

    /** 先验证单账号长等待不能阻止其他账号启动，再占满全局现场，释放一个名额验证轮转。 */
    public static void capacity(LuaKernel kernel, LuaCodeLibrary first, LuaCodeLibrary second, Path dir) throws Exception {
        Path source = dir.resolve("capacity.lua");
        Files.writeString(source, """
                function park() flow.sleep(1) end
                function ping() capacity.record() end
                """);
        var executor = kernel.executor();
        var order = new CopyOnWriteArrayList<UUID>();
        kernel.functions().register("capacity", "record", Side.SERVER, LuaCallable.RunThread.LUA, (context, args) -> {
            order.add(context.callId());
            return CompletableFuture.completedFuture(List.of());
        });
        var refs = new ArrayList<LuaRef>();
        var waiting = new ArrayList<LuaRef.Frame>();
        try {
            int firstParked = LuaExecutorImpl.MAX_ACCOUNT_CONTEXTS;
            for (int i = 0; i < firstParked; ++i) {
                var ref = first.instantiate("capacity.lua");
                refs.add(ref);
                waiting.add(ref.call("park"));
            }
            for (var frame : waiting) suspended(executor, frame);
            try (var a = first.instantiate("capacity.lua"); var b = first.instantiate("capacity.lua");
                 var c = first.instantiate("capacity.lua"); var other = second.instantiate("capacity.lua")) {
                var removed = a.call("ping");
                var next = a.call("ping");
                check(executor.state(removed) == State.QUEUED && executor.state(next) == State.QUEUED,
                        "单个账号占用了预留现场");
                var probe = other.call("ping");
                done(executor, probe);
                check(order.equals(List.of(probe.invocation().callId())) && executor.state(removed) == State.QUEUED,
                        "已达上限的账号阻塞了其他账号，或提前使用了保留名额");
                order.clear();
                for (int i = firstParked; i < 1024; ++i) {
                    var ref = second.instantiate("capacity.lua");
                    refs.add(ref);
                    waiting.add(ref.call("park"));
                }
                for (int i = firstParked; i < waiting.size(); ++i) suspended(executor, waiting.get(i));
                check(executor.cancel(removed), "满载时无法取消尚未分配现场的队首");
                cancelled(executor, removed);
                check(executor.state(next) == State.QUEUED && first.pendingCalls().size() == firstParked + 1,
                        "取消排队请求错误释放现场额度或遗漏清理");
                var jobs = List.of(next, b.call("ping"), c.call("ping"), other.call("ping"));
                for (var job : jobs) check(executor.state(job) == State.QUEUED, "满载时提前分配了执行现场");
                check(executor.cancel(waiting.getFirst()), "满载时无法取消挂起调用");
                cancelled(executor, waiting.getFirst());
                for (var job : jobs) done(executor, job);
                check(order.size() == jobs.size() && order.subList(0, 2).contains(jobs.getLast().invocation().callId()),
                        "一个账号的积压调用占满调度机会，或已取消的请求仍被执行");
            }
            executor.tick();
            for (int i = 1; i < waiting.size(); ++i) done(executor, waiting.get(i));
            check(first.pendingCalls().isEmpty() && second.pendingCalls().isEmpty(), "满载恢复后遗留未完成请求");
        } finally {
            refs.forEach(LuaRef::close);
            kernel.functions().unregister("capacity", "record");
            Files.deleteIfExists(source);
        }
    }

    private static void suspended(LuaExecutor executor, LuaRef.Frame frame) throws Exception {
        long start = System.nanoTime();
        var result = frame.results().toCompletableFuture();
        while (executor.state(frame) != State.SUSPENDED) {
            if (result.isDone()) {
                result.get();
                throw new AssertionError("预期挂起的脚本已提前结束");
            }
            check(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(10), "等待 Lua 挂起超时");
            Thread.sleep(1);
        }
    }

    private static void done(LuaExecutor executor, LuaRef.Frame frame) throws Exception {
        check(frame.results().toCompletableFuture().get(10, TimeUnit.SECONDS).isEmpty(), "空返回值数量错误");
        check(executor.state(frame) == State.DONE && !executor.cancel(frame), "已结束的帧仍可取消");
        try {
            frame.target();
            throw new AssertionError("已结束的帧仍持有值节点");
        } catch (IllegalStateException expected) {
            // 帧持有者可以查看结果，但已不能访问执行现场。
        }
    }

    private static void cancelled(LuaExecutor executor, LuaRef.Frame frame) throws Exception {
        try {
            frame.results().toCompletableFuture().get(10, TimeUnit.SECONDS);
            throw new AssertionError("取消的帧正常返回");
        } catch (ExecutionException failure) {
            if (!(failure.getCause() instanceof CancellationException)) throw failure;
        } catch (CancellationException expected) {
            // 直接取消的 Future。
        }
        check(executor.state(frame) == State.CANCELLED, "取消结果尚未释放执行现场");
    }

    private static void check(boolean test, String message) {
        if (!test) throw new AssertionError(message);
    }
}

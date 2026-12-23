package org.blackhuhu.commandsystem.subsystem.lua;

import org.blackhuhu.commandsystem.api.subsystem.lua.RegisterLuaFunction;
import org.blackhuhu.commandsystem.api.subsystem.lua.RegisterLuaHost;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.LuaFunction;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;
import org.squiddev.cobalt.LuaState;
import org.squiddev.cobalt.LuaThread;

import java.util.*;
import java.util.concurrent.*;

/** 只在游戏验收中注册的宿主。每个回复均从正常的 Lua 函数入口返回，不手动推进生产片段。 */
@Version("1.0")
@RegisterLuaHost("isolation")
public final class LuaKernelChecks implements LuaFunction {
    private static final Map<LuaState, UUID> VMS = Collections.synchronizedMap(new WeakHashMap<>());
    private final CyclicBarrier overlap = new CyclicBarrier(2);
    private final Map<Integer, LuaThread> threads = new HashMap<>();
    private final ArrayList<Runnable> replies = new ArrayList<>();
    private int round = 1;
    private Object closure;
    private LuaState state;
    private volatile boolean atStop;

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError("Lua 核心 " + message);
    }

    private static CompletionStage<List<ValueContainer>> value(Object item) {
        var data = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("value", item));
        return CompletableFuture.completedStage(List.of(data.get("value").orElseThrow()));
    }

    @RegisterLuaFunction
    @Override public CompletionStage<List<ValueContainer>> function(List<ValueContainer> args) {
        return CompletableFuture.completedStage(args);
    }

    @RegisterLuaFunction("回显")
    private CompletionStage<List<ValueContainer>> echo(List<ValueContainer> args) {
        return CompletableFuture.completedStage(args);
    }

    @RegisterLuaFunction
    private CompletionStage<List<ValueContainer>> identity(List<ValueContainer> args) {
        var vm = LuaSlice.current().state();
        return value(VMS.computeIfAbsent(vm, ignored -> UUID.randomUUID()).toString());
    }

    @RegisterLuaFunction
    private CompletionStage<List<ValueContainer>> worker(List<ValueContainer> args) {
        return value(Side.current().name() + "/" + Thread.currentThread().getName());
    }

    @RegisterLuaFunction
    private CompletionStage<List<ValueContainer>> capacity(List<ValueContainer> args) {
        return value((long) LuaScheduler.WORKERS);
    }

    @RegisterLuaFunction
    private CompletionStage<List<ValueContainer>> atStop(List<ValueContainer> args) { return value(atStop); }

    /** 测试专用屏障。可控地使另一帧保持排队，直到关服要求运行片段退出。 */
    @RegisterLuaFunction
    private CompletionStage<List<ValueContainer>> stopGate(List<ValueContainer> args) {
        var slice = LuaSlice.current();
        atStop = true;
        long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(40);
        while (!slice.interrupted && !slice.finished()) {
            if (System.nanoTime() >= limit) throw new AssertionError("关服未请求 Lua 片段让出执行权");
            java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(2));
        }
        return CompletableFuture.completedStage(List.of());
    }

    @RegisterLuaFunction
    private CompletionStage<List<ValueContainer>> pause(List<ValueContainer> args) throws Exception {
        var slice = LuaSlice.current();
        var vm = slice.state();
        int id = args.getFirst().toJava(Long.class).intValue();
        int step = args.get(2).toJava(Long.class).intValue();
        check(args.size() == 4 && args.get(1).current().isNull() && args.get(3).current().isNull(), "nil 位置错乱");
        check(id >= 1 && id <= 8 && vm.getCurrentThread() == slice.current, "宿主进入时协程不符");
        if (step == 1 && id <= 2) {
            // 只在首轮用两条线程重叠进入。之后每轮所有八个请求到齐才异步回包。
            if (id == 1) slice.interrupt();
            overlap.await(5, TimeUnit.SECONDS);
            check(vm.getCurrentThread() == slice.current && LuaSlice.active(vm) == slice, "并发覆盖当前协程");
            check(vm.isInterrupted() == (id == 1), "定向中断污染其他协程");
        }
        var future = new CompletableFuture<List<ValueContainer>>();
        synchronized (this) {
            if (state == null) state = vm;
            var method = LuaThread.getCallstackFunction(vm, 1);
            if (closure == null) closure = method;
            check(state == vm && method != null && closure == method, "本端 VM 或账号内闭包没有复用");
            check(step == round, "提前唤醒或重复进入");
            var old = threads.putIfAbsent(id, slice.current);
            check(old == null || old == slice.current, "换线程后协程被替换");
            replies.add(() -> future.complete(args));
            if (replies.size() == 8) {
                check(threads.size() == 8 && new HashSet<>(threads.values()).size() == 8, "协程串用");
                var batch = List.copyOf(replies);
                replies.clear();
                round++;
                if (round == 129) {
                    threads.clear();
                    closure = null;
                    state = null;
                }
                Thread.startVirtualThread(() -> batch.forEach(Runnable::run));
            }
        }
        return future;
    }
}

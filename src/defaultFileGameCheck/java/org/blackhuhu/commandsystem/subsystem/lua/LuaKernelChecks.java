package org.blackhuhu.commandsystem.subsystem.lua;

import org.blackhuhu.commandsystem.api.subsystem.lua.RegisterLuaFunction;
import org.blackhuhu.commandsystem.api.subsystem.lua.RegisterLuaHost;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.squiddev.cobalt.*;
import org.squiddev.cobalt.debug.DebugFrame;
import org.squiddev.cobalt.function.LuaFunction;
import org.squiddev.cobalt.function.ResumableVarArgFunction;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import java.util.stream.IntStream;

/** 由测试注册句柄驱动。每次只推进指定片段，线程和同步点只存在于测试源集。 */
@Version("1.0")
@RegisterLuaHost("isolation")
public final class LuaKernelChecks implements org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.LuaFunction {
    private static final int ROUNDS = 128;
    private static final ThreadLocal<Worker> ENTERED = new ThreadLocal<>();
    private static final Map<LuaState, UUID> VMS = Collections.synchronizedMap(new WeakHashMap<>());

    @RegisterLuaFunction
    @Override public CompletionStage<List<ValueContainer>> function(List<ValueContainer> args) {
        return CompletableFuture.completedStage(args);
    }

    @RegisterLuaFunction("回显")
    private CompletionStage<List<ValueContainer>> echo(List<ValueContainer> args) {
        return CompletableFuture.completedStage(args);
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError("Lua 核心 " + label);
    }

    private static final class Worker {
        final LuaSlice slice;
        final int index;
        final CyclicBarrier barrier;
        final LuaThread thread;
        LuaFunction closure;
        Thread last;
        int round;
        CompletableFuture<List<ValueContainer>> result;
        List<ValueContainer> args;

        Worker(LuaSlice slice, int index, CyclicBarrier barrier) {
            this.slice = slice;
            this.index = index;
            this.barrier = barrier;
            thread = slice.current;
        }
    }

    /** 只有真实 Lua 调用会进入这个宿主。让所有线程同时停在解释器内部，再核对当前协程。 */
    @RegisterLuaFunction
    private CompletionStage<List<ValueContainer>> pause(List<ValueContainer> args) {
        var worker = Objects.requireNonNull(ENTERED.get());
        var vm = worker.slice.state();
        check(worker.thread == vm.getCurrentThread() && LuaSlice.active(vm) == worker.slice, "进入宿主时协程错误");
        var function = LuaThread.getCallstackFunction(vm, 1);
        if (worker.round == 0) worker.closure = function;
        check(function != null && worker.closure == function, "切换工作线程丢失调用栈");
        check(args.size() == 4 && args.get(0).toJava(Long.class) == worker.index + 1L
                && args.get(1).current().isNull() && args.get(2).toJava(Long.class) == worker.round + 1L
                && args.get(3).current().isNull(), "实参、私有字段或 nil 位置错乱");
        worker.result = new CompletableFuture<>();
        worker.args = args;
        try {
            worker.barrier.await(5, TimeUnit.SECONDS);
        } catch (Exception failure) {
            throw new AssertionError("同一 VM 的多个 Lua 调用未并行到达", failure);
        }
        check(vm.getCurrentThread() == worker.thread && LuaSlice.active(vm) == worker.slice, "并发覆盖当前协程");
        check(vm.isInterrupted() == (worker.index == 0 && worker.round == 0), "定向中断污染其他协程");
        return worker.result;
    }

    public static Supplier<DataObject> delay(org.blackhuhu.commandsystem.api.subsystem.lua.LuaSlice input) {
        var slice = (LuaSlice) input;
        var worker = new Worker(slice, 0, new CyclicBarrier(1, slice::interrupt));
        advance(worker);
        return () -> {
            check(worker.result.complete(worker.args), "迟到回包已被消费");
            try {
                step(slice, 16000);
                throw new AssertionError("已撤销的片段仍可恢复");
            } catch (CancellationException cancelled) {
                return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("rejected", true));
            }
        };
    }

    public static DataObject verify(String mode, List<org.blackhuhu.commandsystem.api.subsystem.lua.LuaSlice> input) {
        // 只有隔离检查需要观测实际的 VM 和当前协程，业务接口不暴露这两个对象。
        var slices = input.stream().map(LuaSlice.class::cast).toList();
        var vm = slices.getFirst().state();
        check(slices.stream().allMatch(s -> s.state() == vm), "同一端出现多个 LuaState");
        var result = new org.blackhuhu.commandsystem.util.data_object.DataObject(
                Map.of("vm", VMS.computeIfAbsent(vm, ignored -> UUID.randomUUID())));
        switch (mode) {
            case "parallel" -> {
                parallel(slices);
                result.put("resumes", (long) ROUNDS * slices.size());
            }
            case "shared" -> {
                var reads = slices.stream().map(slice -> CompletableFuture.runAsync(() -> {
                    check(step(slice, 16000) == null && slice.transferring(), "未在共享上值访问前移交");
                }, Thread::startVirtualThread)).toList();
                reads.forEach(CompletableFuture::join);
                var writes = slices.stream().map(slice -> CompletableFuture.supplyAsync(() ->
                        step(slice, 16000).getFirst().toJava(Long.class).intValue(), Thread::startVirtualThread)).toList();
                var values = writes.stream().map(CompletableFuture::join).sorted().toList();
                check(values.equals(IntStream.rangeClosed(1, slices.size()).boxed().toList()), "共享加一丢失或重复 " + values);
                result.put("updates", (long) values.size());
            }
            case "fail", "exhaust" -> {
                var slice = slices.getFirst();
                check(step(slice, 16000) == null && slice.transferring(), "失败脚本没有移交共享访问");
                try {
                    step(slice, 16000);
                    throw new AssertionError("未向调用方报告预期错误");
                } catch (CompletionException error) {
                    String expected = mode.equals("fail") ? "rollback" : "超出执行限额";
                    check(error.getCause() instanceof LuaError && LuaValues.diagnostic(error.getCause()).contains(expected)
                            && slice.finished(), "共享操作返回了意外结果 " + error);
                }
            }
            case "single" -> {
                int suspensions = 0;
                var slice = slices.getFirst();
                List<ValueContainer> value;
                do {
                    value = step(slice, 64);
                    check(++suspensions <= 10000, "调用未结束");
                } while (!slice.finished());
                result.put("segments", (long) suspensions);
                result.put("value", value.getFirst().toJava(Long.class));
            }
            case "nested" -> result.put("value", nested(slices.getFirst()));
            case "utf8" -> {
                var values = step(slices.getFirst(), 16000);
                check(values.size() == 4 && "中文".equals(values.getFirst().toJava(String.class))
                        && values.get(1).current().isNull() && values.getLast().current().isNull(),
                        "中文返回值或 nil 丢失");
                var table = values.get(2).toJava(DataObject.class);
                result.put("value", table.get("数值").orElseThrow().toJava(Long.class));
            }
            default -> throw new AssertionError("未知 Lua 核心测试 " + mode);
        }
        return result;
    }

    /** 外层仅充当 Cobalt 的协程调用者，子协程执行来自文件网的实际代码页。 */
    private static long nested(LuaSlice source) {
        var vm = source.state();
        var child = source.current;
        var parent = new LuaSlice(vm, new ResumableVarArgFunction<Void>() {
            @Override protected Varargs invoke(LuaState state, DebugFrame frame, Varargs args)
                    throws LuaError, UnwindThrowable {
                return LuaThread.resume(state, child, Constants.NONE);
            }
            @Override public Varargs resume(LuaState state, Void ignored, Varargs values) {
                check(state.getCurrentThread() != child && child.getStatus() == LuaThread.Status.DEAD,
                        "子协程完成后未切回父协程");
                return values;
            }
        });
        var root = parent.current;
        check(step(parent, 40) == null && parent.current == child && root.getStatus() == LuaThread.Status.NORMAL
                && child.getStatus() == LuaThread.Status.SUSPENDED, "时间片未停在子协程");
        var output = CompletableFuture.supplyAsync(() -> step(parent, 16000), Thread::startVirtualThread).join();
        check(parent.finished() && parent.current == root, "嵌套协程异线程恢复丢失父栈");
        return output.getFirst().toJava(Long.class);
    }

    private static List<ValueContainer> step(org.blackhuhu.commandsystem.api.subsystem.lua.LuaSlice slice, int limit) {
        var vm = ((LuaSlice) slice).state();
        check(LuaSlice.active(vm) == null && vm.getCurrentThread() == vm.getMainThread(), "工作线程残留执行现场");
        try {
            return slice.resume(limit);
        } catch (LuaError error) {
            throw new CompletionException(error);
        } finally {
            check(LuaSlice.active(vm) == null && vm.getCurrentThread() == vm.getMainThread()
                    && !vm.isInterrupted(), "片段退出后污染了 VM");
        }
    }

    private static void parallel(List<LuaSlice> slices) {
        int count = slices.size();
        check(count >= 2, "并发样例不足");
        var both = new CyclicBarrier(count, new Runnable() {
            private boolean first = true;
            @Override public void run() {
                if (!first) return;
                first = false;
                var target = slices.getFirst();
                try {
                    target.resume(1);
                    throw new AssertionError("允许同一现场重入");
                } catch (IllegalStateException expected) {
                    check(expected.getMessage().contains("正在执行"), "错误的重入拒绝原因");
                } catch (LuaError failure) { throw new AssertionError(failure); }
                target.interrupt();
            }
        });
        var workers = IntStream.range(0, count).mapToObj(i -> new Worker(slices.get(i), i, both)).toList();
        var lanes = IntStream.range(0, count).mapToObj(i ->
                Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("lua-check-" + i).factory())).toList();
        try {
            for (int round = 0; round <= ROUNDS; round++) {
                var batch = new ArrayList<CompletableFuture<Void>>();
                for (var worker : workers) {
                    worker.round = round;
                    batch.add(CompletableFuture.runAsync(() -> advance(worker), lanes.get((worker.index + round) % count)));
                }
                CompletableFuture.allOf(batch.toArray(CompletableFuture[]::new)).orTimeout(7, TimeUnit.SECONDS).join();
                if (round == ROUNDS) break;
                for (var worker : workers) {
                    check(worker.closure == workers.getFirst().closure, "同一账号同一版重复构造闭包");
                    check(worker.result.complete(worker.args), "宿主回包被提前消费");
                }
            }
        } finally {
            lanes.forEach(ExecutorService::shutdownNow);
        }
    }

    private static void advance(Worker worker) {
        check(worker.last != Thread.currentThread(), "恢复没有切换线程");
        worker.last = Thread.currentThread();
        var slice = worker.slice;
        ENTERED.set(worker);
        try {
            if (worker.index == 0 && worker.round == 1)
                check(step(slice, 16000) == null && !slice.finished() && !slice.transferring(), "目标协程未单独中断");
            var reply = step(slice, 16000);
            if (worker.round == ROUNDS) {
                check(slice.finished() && reply.size() == 4 && reply.getFirst().toJava(Long.class) == worker.index + 1L
                        && reply.get(1).current().isNull()
                        && reply.get(2).toJava(Long.class) == (ROUNDS * (ROUNDS + 1) / 2 + worker.index + 1L)
                        && reply.get(3).current().isNull(), "恢复后返回值、局部变量或跨页结果错误");
            } else {
                check(reply == null && !slice.finished() && slice.waiting(), "宿主未挂起当前调用");
            }
        } finally {
            ENTERED.remove();
        }
    }
}

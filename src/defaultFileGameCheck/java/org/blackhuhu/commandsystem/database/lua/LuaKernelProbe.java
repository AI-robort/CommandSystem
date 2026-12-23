package org.blackhuhu.commandsystem.database.lua;

import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.subsystem.lua.RegisterLuaFunction;
import org.blackhuhu.commandsystem.api.subsystem.lua.RegisterLuaHost;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.LuaValueProbe;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/** 隔离游戏专用的异步宿主。测试通过正常脚本发出请求和回包，不接触调度队列或协程。 */
@Version("1.0")
@RegisterLuaHost("gate")
public final class LuaKernelProbe {
    private final Map<String, CompletableFuture<List<ValueContainer>>> waits = new ConcurrentHashMap<>();
    private final AtomicLong order = new AtomicLong();

    private static String key(List<ValueContainer> args) { return args.getFirst().toJava(String.class); }

    private static CompletionStage<List<ValueContainer>> flag(boolean value) {
        var fields = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("value", value));
        return CompletableFuture.completedStage(List.of(fields.get("value").orElseThrow()));
    }

    /** 测试侧通过签发的句柄逐一放行。用随机令牌隔离两端本轮占用的线程。 */
    @Version("1.0") @RegisterDataHandle(value = "test:lua-worker", localOnly = true)
    public static final class Worker {
        private static final Map<String, Worker> active = new ConcurrentHashMap<>();
        private final CompletableFuture<DataObject> entered = new CompletableFuture<>();
        private final CompletableFuture<Void> resume = new CompletableFuture<>();

        public static DataHandle getHandle(DataTable table, DataObject input) {
            var key = input.get("token").orElseThrow().toJava(String.class);
            var worker = new Worker();
            if (active.putIfAbsent(key, worker) != null) return table.handle(Map.of());
            var gates = table.bridges("test:lua-value", LuaValueProbe.class);
            return table.handle(Map.of(
                    "read", gates.watch((storage, owner, dirty) -> worker.entered, () -> true),
                    "release", gates.watch((storage, owner, dirty) -> {
                        active.remove(key, worker);
                        worker.resume.complete(null);
                        return CompletableFuture.completedStage(new org.blackhuhu.commandsystem.util.data_object.DataObject());
                    }, () -> true)));
        }
    }

    @RegisterLuaFunction
    private CompletionStage<List<ValueContainer>> block(List<ValueContainer> args) throws Exception {
        var worker = Worker.active.get(key(args));
        worker.entered.complete(new org.blackhuhu.commandsystem.util.data_object.DataObject());
        worker.resume.get(10, TimeUnit.SECONDS);
        return CompletableFuture.completedStage(List.of());
    }

    @RegisterLuaFunction
    private CompletionStage<List<ValueContainer>> order(List<ValueContainer> args) {
        var data = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("order", order.incrementAndGet()));
        return CompletableFuture.completedStage(List.of(data.get("order").orElseThrow()));
    }

    @RegisterLuaFunction
    private CompletionStage<List<ValueContainer>> park(List<ValueContainer> args) {
        return new CompletableFuture<>();
    }

    @RegisterLuaFunction
    private CompletionStage<List<ValueContainer>> hold(List<ValueContainer> args) {
        var result = new CompletableFuture<List<ValueContainer>>();
        if (waits.putIfAbsent(key(args), result) != null) throw new IllegalStateException("重复等待 " + key(args));
        return result;
    }

    @RegisterLuaFunction
    private CompletionStage<List<ValueContainer>> waiting(List<ValueContainer> args) {
        return flag(waits.containsKey(key(args)));
    }

    @RegisterLuaFunction
    private CompletionStage<List<ValueContainer>> release(List<ValueContainer> args) {
        var future = waits.remove(key(args));
        return flag(future != null && future.complete(args.subList(1, args.size())));
    }

    @RegisterLuaFunction
    private CompletionStage<List<ValueContainer>> later(List<ValueContainer> args) {
        return CompletableFuture.supplyAsync(() -> args, CompletableFuture.delayedExecutor(5, TimeUnit.MILLISECONDS));
    }

    @RegisterLuaFunction
    private CompletionStage<List<ValueContainer>> early(List<ValueContainer> args) {
        // 精确覆盖“订阅已完成，LuaThread.yield 尚未返回”这一窗口。
        return new CompletableFuture<>() {
            @Override public <U> CompletableFuture<U> thenApply(Function<? super List<ValueContainer>, ? extends U> fn) {
                CompletableFuture<U> result = super.thenApply(fn);
                complete(args);
                return result;
            }
        };
    }

    @RegisterLuaFunction
    private CompletionStage<List<ValueContainer>> fail(List<ValueContainer> args) {
        var failure = new CompletableFuture<List<ValueContainer>>();
        CompletableFuture.delayedExecutor(5, TimeUnit.MILLISECONDS).execute(() ->
                failure.completeExceptionally(new IllegalStateException("宿主失败")));
        return failure;
    }
}

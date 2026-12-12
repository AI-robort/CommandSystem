package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.lua.LuaExecutor;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemData;
import org.blackhuhu.commandsystem.api.database.file_web.FileWeb;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaCodeLibrary;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaRef;
import org.blackhuhu.commandsystem.subsystem.database.lua_code_library.LuaSaveCodec;
import org.blackhuhu.commandsystem.util.Side;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.blackhuhu.commandsystem.subsystem.backend.lua.LuaRuntimeCheck.CODEC;
import static org.blackhuhu.commandsystem.subsystem.backend.lua.LuaRuntimeCheck.open;

/** 用真实 Cobalt 和可控制回执时机的后端核对串行预检与跨存档重放。 */
final class LuaCommandCheck {
    private static final String SCRIPT = """
            local stock = 1
            local timer = flow
            function forbidden(input)
                if stock > 0 then
                    stock = stock - 1
                    command.exec(input)
                end
            end
            function verify()
                assert(stock == 1)
                error("订单失败")
            end
            function twice()
                first = command.exec("下单").n
                timer.sleep(1)
                second = command.exec("下单").n
            end
            function uncertain()
                local ok, err = pcall(command.exec, "待确认")
                if not ok then reason = err end
            end
            function inspect() return first, second, reason end
            function readData()
                local pack = command.read("manifest")
                local icon = command.read("icons", "tower")
                return pack.name, icon.info.label
            end
            function badReads()
                assert(not pcall(command.read))
                assert(not pcall(command.read, 1))
                assert(not pcall(command.read, "icons", false))
                assert(not pcall(command.read, "icons", "tower", "extra"))
            end
            """;

    static void run(Path dir) throws Exception {
        var file = dir.resolve("orders.lua");
        Files.writeString(file, SCRIPT);
        var sent = new CopyOnWriteArrayList<String>();
        var waiting = new CompletableFuture<DataObject>();
        try (var kernel = new LuaKernelImpl()) {
            kernel.bind(Side.SERVER, CODEC, (db, input) -> {
                sent.add(input);
                return input.equals("待确认") ? waiting
                        : CompletableFuture.completedFuture(CODEC.builder().put("n", sent.size()).build());
            });
            kernel.init(CODEC.builder().build());
            LuaCodeLibrary.Snapshot saved;
            LuaCodeLibrary.Snapshot unknown;
            try (var db = open(kernel, dir)) {
                var lib = db.get(LuaCodeLibrary.KEY, LuaCodeLibrary.class).orElseThrow();
                try (var ref = lib.instantiate("orders.lua")) {
                    readData(kernel, db, ref);
                    for (String input : List.of("下单", "待确认")) {
                        expectError(ref.call("forbidden", CODEC.registry().fromJava(input)), "共享操作");
                        check(sent.isEmpty(), "共享操作被拒绝前已经发送指令");
                    }
                    expectError(ref.call("verify"), "订单失败");
                    saved = capture(kernel, lib, ref.call("twice"));
                    check(sent.equals(List.of("下单")), "只读能力别名无法挂起或首条指令提交次数异常");
                    unknown = capture(kernel, lib, ref.call("uncertain"));
                }
            }
            var first = restore(kernel, dir, saved);
            check(CODEC.registry().toJava(first.get(0), Long.class) == 1
                    && CODEC.registry().toJava(first.get(1), Long.class) == 3
                    && sent.equals(List.of("下单", "待确认", "下单")), "重跑未复用旧回执或错误合并同文的下一条指令");
            // 旧运行晚到的回执不能改动已经保存的快照。
            waiting.complete(CODEC.builder().build());
            var result = restore(kernel, dir, unknown);
            check(CODEC.registry().toJava(result.get(2), String.class).contains("结果未知")
                    && sent.size() == 3, "未确认的在途指令被重复投递");
            Files.writeString(file, SCRIPT.replace("待确认", "另一张订单"));
            result = restore(kernel, dir, unknown);
            check(CODEC.registry().toJava(result.get(2), String.class).contains("不一致")
                    && sent.size() == 3, "代码改变后误用了旧步骤");
        }
    }

    /** 由当前数据库的异步读取方法控制回包时机，同一 Lua 协程须分两次挂起并恢复。 */
    private static void readData(LuaKernelImpl kernel, DatabaseRegistry db, LuaRef ref) throws Exception {
        var calls = new CopyOnWriteArrayList<DataObject>();
        var manifest = new CompletableFuture<DataObject>();
        var icon = new CompletableFuture<DataObject>();
        db.registerAsyncDataGetter(CommandSystemData.READ, FileWeb.KEY, (storage, args) -> {
            calls.add(args);
            return calls.size() == 1 ? manifest : icon;
        });
        var frame = ref.call("readData");
        awaitRead(kernel, frame, calls, 1);
        check(calls.getFirst().values().size() == 1 && calls.getFirst().getString("key").equals("manifest"),
                "读取控制包只应传入业务键");
        manifest.complete(CODEC.builder().put("name", "建造者").build());
        awaitRead(kernel, frame, calls, 2);
        var next = calls.getLast();
        check(next.values().size() == 2 && next.getString("key").equals("icons") && next.getString("id").equals("tower"),
                "读取多实例缓存时丢失键或实例名");
        icon.complete(CODEC.builder().put("info.label", "塔").build());
        var result = frame.results().toCompletableFuture().get(5, TimeUnit.SECONDS);
        check(result.size() == 2 && CODEC.registry().toJava(result.getFirst(), String.class).equals("建造者")
                && CODEC.registry().toJava(result.getLast(), String.class).equals("塔"), "数据快照未恢复到原调用帧");
        ref.call("badReads").results().toCompletableFuture().get(5, TimeUnit.SECONDS);
        check(calls.size() == 2, "错误的参数数量或类型不应发起数据库调用");
    }

    private static void awaitRead(LuaKernelImpl kernel, LuaRef.Frame frame, List<DataObject> calls, int count)
            throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (calls.size() < count || kernel.executor().state(frame) != LuaExecutor.State.SUSPENDED) {
            if (frame.results().toCompletableFuture().isDone()) {
                frame.results().toCompletableFuture().get();
                throw new AssertionError("数据返回前读取帧提前完成");
            }
            check(System.nanoTime() < deadline, "等待第 " + count + " 次数据读取挂起超时");
            Thread.sleep(1);
        }
    }

    private static LuaCodeLibrary.Snapshot capture(LuaKernelImpl kernel, LuaCodeLibrary lib, LuaRef.Frame frame)
            throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (kernel.executor().state(frame) != LuaExecutor.State.SUSPENDED) {
            if (frame.results().toCompletableFuture().isDone()) {
                frame.results().toCompletableFuture().get();
                throw new AssertionError("预期挂起");
            }
            check(System.nanoTime() < deadline, "等待挂起超时");
            Thread.sleep(1);
        }
        var saved = LuaSaveCodec.decode(LuaSaveCodec.encode(lib.snapshot(), CODEC), CODEC);
        check(kernel.executor().cancel(frame), "挂起调用取消失败");
        frame.results().handle((v, e) -> e).toCompletableFuture().get(5, TimeUnit.SECONDS);
        return saved;
    }

    private static List<DataValue> restore(LuaKernelImpl kernel, Path dir, LuaCodeLibrary.Snapshot snapshot)
            throws Exception {
        try (var db = open(kernel, dir)) {
            var lib = db.get(LuaCodeLibrary.KEY, LuaCodeLibrary.class).orElseThrow();
            lib.restore(snapshot);
            check(lib.replayPendingCalls() == 1, "重跑数量不符");
            var ref = lib.ref(snapshot.pendingCalls().getFirst().refKey()).orElseThrow();
            var result = ref.call("inspect").results().toCompletableFuture();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!result.isDone()) {
                check(System.nanoTime() < deadline, "重跑未完成");
                kernel.executor().tick();
                Thread.sleep(1);
            }
            return result.get();
        }
    }

    private static void expectError(LuaRef.Frame frame, String reason) throws Exception {
        try {
            frame.results().toCompletableFuture().get(5, TimeUnit.SECONDS);
            throw new AssertionError("预期异常 " + reason);
        } catch (ExecutionException expected) {
            String text = expected.getCause().getMessage();
            check(text.contains(reason) && text.contains("orders.lua:") && text.contains("stack traceback"), text);
        }
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}

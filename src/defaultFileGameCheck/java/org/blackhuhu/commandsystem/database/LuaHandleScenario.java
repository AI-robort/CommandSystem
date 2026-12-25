package org.blackhuhu.commandsystem.database;

import org.blackhuhu.commandsystem.api.subsystem.lua.LuaFrame;
import org.blackhuhu.commandsystem.api.subsystem.lua.LuaPrivateFunctionTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.LuaFunction;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.luaRef;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;

/** 玩家只经已注册的句柄取得 luaRef 和它的私有函数表。 */
final class LuaHandleScenario {
    private static final Path DIR = Path.of("config/command_system/lua-check");
    private static final String MAIN = "lua-check/main.lua";
    private static final String OTHER = "lua-check/other.lua";
    private static final String KERNEL = "lua-check/kernel.lua";
    private final BiFunction<String, DataObject, DataHandle> issue;
    private final UUID player;
    private String generated;
    private UUID manualFrame, autoFrame;
    private UUID kernelId;
    private luaRef old, second, control;
    private DataHandle oldHandle;
    private LuaPrivateFunctionTable oldFunctions;

    LuaHandleScenario(BiFunction<String, DataObject, DataHandle> issue, UUID player) {
        this.issue = issue;
        this.player = player;
    }

    private static void check(boolean test, String message) {
        if (!test) throw new AssertionError("Lua " + message);
    }

    private static void write(String name, String text) {
        try {
            Files.createDirectories(DIR.resolve(name).getParent());
            Files.writeString(DIR.resolve(name), text);
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
    }

    private static DataObject data(Map<String, ?> values) {
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(values);
    }

    private DataHandle open(String path, String id, luaRef.Creation creation) {
        var input = data(Map.of("path", path));
        if (id != null) input.put("luaID", id);
        if (creation != null) input.put("creation", creation);
        var handle = issue.apply("lua_instance", input);
        check(handle.getBridges().keySet().equals(Set.of("read")), "没有签发 " + path);
        return handle;
    }

    private static <T> T await(CompletionStage<T> result) {
        return result.toCompletableFuture().orTimeout(10, TimeUnit.SECONDS).join();
    }

    private static DataObject readRef(DataHandle handle) {
        var output = await(handle.get("read", null));
        // 同账号的另一个帧可能恰好提交了新快照。只重读未提交的申请，沿用原授权，不重发脚本调用。
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (output.get("errorCode").isPresent() && "REAPPLY".equals(text(output, "errorCode"))
                && System.nanoTime() < deadline) {
            java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
            output = await(handle.get("read", null));
        }
        if (output.get("errorCode").isPresent())
            throw new AssertionError("Lua 申请失败 " + text(output, "errorCode") + " "
                    + output.get("detail").map(v -> v.toJava(String.class)).orElse(""));
        return output;
    }

    private static luaRef ref(DataHandle handle) {
        return readRef(handle).get("ref").orElseThrow().toJava(luaRef.class);
    }

    private static LuaPrivateFunctionTable functions(DataObject answer) {
        return answer.get("functions").orElseThrow().toJava(LuaPrivateFunctionTable.class);
    }

    private static String text(DataObject data, String key) {
        return data.get(key).orElseThrow().toJava(String.class);
    }

    private static void error(DataHandle handle, String code) {
        var output = await(handle.get("read", null));
        check(output.get("ref").isEmpty() && code.equals(text(output, "errorCode")), "预期错误 " + code);
    }

    private static boolean dirty(DataHandle handle) {
        return handle.getBridges().get("read").getDirtyMark().getAsBoolean();
    }

    private static void waitDirty(DataHandle handle) {
        waitFor(() -> dirty(handle), "未收到依赖通知");
    }

    private static void waitFor(BooleanSupplier ready, String message) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (!ready.getAsBoolean()) {
            check(System.nanoTime() < deadline, message);
            try { Thread.sleep(20); }
            catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
        }
    }

    private static void set(luaRef ref, long number) {
        var input = data(Map.of("number", number));
        await(ref.put("score", input));
        input.put("number", 9999L);
    }

    private static long number(luaRef ref) {
        var object = await(ref.get("score")).orElseThrow().toJava(DataObject.class);
        long value = object.get("number").orElseThrow().toJava(Long.class);
        object.put("number", 9999L);
        return value;
    }

    private static Throwable failed(CompletionStage<?> pending) {
        try { await(pending); throw new AssertionError("Lua 帧应以异常结束"); }
        catch (CompletionException failure) { return failure.getCause(); }
        catch (CancellationException cancelled) { return cancelled; }
    }

    private static WeakReference<luaRef> release(luaRef ref) {
        set(ref, 78);
        return new WeakReference<>(ref);
    }

    private static UUID leavePending(luaRef ref) {
        set(ref, 72);
        ref.call("park", List.of());
        return ref.getFrames().getFirst().getCallId();
    }

    private static DataObject result(CompletionStage<List<ValueContainer>> call) {
        var values = await(call);
        check(values.size() == 1, "指令必须交付一张结果表");
        return values.getFirst().toJava(DataObject.class);
    }

    private static DataObject exec(luaRef ref, String text) {
        return result(ref.call("send", args(text)));
    }

    private static void denied(DataObject reply, String code) {
        check(reply.get("errorCode").isPresent() && code.equals(text(reply, "errorCode"))
                && reply.values().size() == 1, "指令未返回预期错误 " + code + " / " + reply.values());
    }

    private void commands(boolean client, boolean integrated) {
        var ref = ref(open("lua-check/commands.lua", "commands", null));
        var local = result(ref.call("database", List.of()));
        check(!local.get("system").orElseThrow().toJava(Boolean.class)
                        && local.get("remote").orElseThrow().toJava(Boolean.class) == client
                        && text(local, "request").equals("query.lua"), "数据库宿主的本端、远端或玩家授权错误");
        var who = result(ref.call("delayed", args("lua-check who")));
        check(text(who, "actor").equals(player.toString()) && text(who, "side").equals(client ? "CLIENT" : "SERVER"),
                "指令来源或逻辑端错误");
        denied(exec(ref, "lua-check missing"), "UNKNOWN_COMMAND");
        String bake = "bake {\"request\":\"test:build-result#commandProbe\"}";
        denied(exec(ref, bake), "FORBIDDEN");
        denied(exec(ref, "  "), "INVALID_ARGUMENT");
        denied(result(ref.call("send", args(5L))), "INVALID_ARGUMENT");
        denied(result(ref.call("send", List.of())), "INVALID_ARGUMENT");
        denied(result(ref.call("send", args("lua-check who", UUID.randomUUID().toString()))), "INVALID_ARGUMENT");
        if (client) {
            var round = exec(ref, "lua-check ask 23");
            check(text(round, "actor").equals(player.toString()) && text(round, "side").equals("CLIENT")
                    && round.get("server").orElseThrow().toJava(Boolean.class)
                    && round.get("n").orElseThrow().toJava(Long.class) == 23,
                    "Lua 指令没有经服务端脚本回到原玩家");
            return;
        }
        var structured = exec(ref, "lua-check args 42 {\"title\":\"中文 测试\"} [7, 9]");
        check(structured.get("n").orElseThrow().toJava(Long.class) == 42
                && "中文 测试".equals(text(structured.get("options").orElseThrow().toJava(DataObject.class), "title"))
                && structured.get("items").orElseThrow().toJava(List.class).size() == 2, "指令参数或返回结构丢失");
        denied(exec(ref, "lua-check args incorrect {} []"), "INVALID_ARGUMENT");
        denied(exec(ref, "lua-check private"), "NOT_TRANSFERABLE");
        denied(exec(ref, "lua-check position"), "NOT_TRANSFERABLE");
        denied(exec(ref, "lua-check args 1 {\"id\":9007199254740993} []"), "NOT_TRANSFERABLE");
        var failure = exec(ref, "lua-check failure");
        check("TEST_BUSINESS".equals(text(failure, "errorCode")) && "业务拒绝".equals(text(failure, "reason")),
                "指令失败的业务字段丢失");
        denied(exec(ref, "lua-check borrowed"), "FORBIDDEN");
        denied(exec(ref, "lua-check fallback"), "FORBIDDEN");
        check(exec(ref, "lua-check empty").values().isEmpty(), "空指令结果没有返回空表");

        var system = ref(ServerAccountManager.getInstance().call(new CallIdentity.SystemIdentity() {},
                "lua_instance", data(Map.of("path", "lua-check/commands.lua", "luaID", "commands"))));
        check(result(system.call("database", List.of())).get("system").orElseThrow().toJava(Boolean.class),
                "系统脚本的本端查询没有使用系统身份");
        check("system".equals(text(exec(system, "lua-check who"), "actor")), "系统脚本没有保持系统身份");
        var output = issue.apply("test:build-result", null);
        long before = await(output.get("read", null)).get("commandWrites").orElseThrow().toJava(Long.class);
        check(exec(system, bake).get("errorCode").isEmpty(), "系统脚本未能执行本端烘焙指令");
        long after = await(output.get("read", null)).get("commandWrites").orElseThrow().toJava(Long.class);
        check(after == before + 1, "烘焙指令未等待嵌套写入或重复执行");
        denied(exec(system, "lua-check client 11"), "FORBIDDEN");
        if (integrated) {
            var clientReply = exec(ref, "lua-check client 12");
            check(player.toString().equals(text(clientReply, "actor"))
                    && clientReply.get("n").orElseThrow().toJava(Long.class) == 12,
                    "服务端脚本不能调用该玩家的客户端指令");
        } else {
            check(player.toString().equals(text(exec(ref, "lua-check depth 32"), "actor")), "深度 32 未执行");
            denied(exec(ref, "lua-check depth 33"), "DEPTH_LIMIT");
            denied(exec(ref, "lua-check remaining"), "CALL_LIMIT");
            check(exec(ref, "lua-check detached").values().isEmpty(), "父指令提前结束用例失败");
            parked("orphan");
            check(player.toString().equals(text(exec(ref, "lua-check who"), "actor")), "同一个 Ref 的其他调用串用了父指令");
            check(signal("release", "orphan"), "未找到挂起的孤立帧");
            waitFor(() -> await(ref.get("orphanReply")).isPresent(), "父指令结束后子帧未返回");
            check("FRAME_CLOSED".equals(await(ref.get("orphanReply")).orElseThrow().toJava(String.class)),
                    "父指令关闭后重新开了根指令");
        }
    }

    private void references() {
        var issueNew = open(MAIN, null, null);
        var one = ref(issueNew);
        var two = ref(issueNew);
        check(one != two && !one.getLuaID().equals(two.getLuaID()) && one.getFrames().isEmpty(), "省略 ID 未分别创建实例");
        check("MANUAL".equals(one.getCreation()) && one.getPath().equals(MAIN), "默认来源或路径错误");
        set(one, 7);
        check(number(one) == 7 && number(one) == 7 && await(two.get("score")).isEmpty(), "私有值隔离失败");
        check(ref(open("command_system:lua-check/./main.lua", one.getLuaID(), luaRef.Creation.AUTOMATIC)) == one,
                "同一逻辑路径未复用原实例");
        check("MANUAL".equals(one.getCreation()), "重取时覆盖了原来源");

        var automatic = open(MAIN, "short-lived", luaRef.Creation.AUTOMATIC);
        var weak = release(ref(automatic));
        for (int n = 0; n < 5 && !weak.refersTo(null); n++) System.gc();
        check(weak.refersTo(null), "外部释放空闲自动 Ref 后仍被强持有");
        check(await(ref(automatic).get("score")).isEmpty(), "已回收的自动实例保留旧数据");
        var manual = open(MAIN, "held", luaRef.Creation.MANUAL);
        var held = release(ref(manual));
        var active = open(MAIN, "detached-auto", luaRef.Creation.AUTOMATIC);
        var id = leavePending(ref(active));
        System.gc();
        check(held.get() == ref(manual) && number(ref(manual)) == 78, "手动实例丢失数据");
        var pending = ref(active);
        check(number(pending) == 72 && pending.getFrames().size() == 1 && await(pending.cancel(id)),
                "外部放下自动 Ref 后丢失活动帧");

        var concurrent = open(MAIN, "concurrent", null);
        var reads = java.util.stream.IntStream.range(0, 12)
                .mapToObj(i -> concurrent.get("read", null)).toList();
        var expected = ref(concurrent);
        for (var read : reads)
            check(await(read).get("ref").orElseThrow().toJava(luaRef.class) == expected, "并发申请产生重复实例");
    }

    private void frames() {
        var handle = open(MAIN, "active", luaRef.Creation.AUTOMATIC);
        var ref = ref(handle);
        check(!dirty(handle), "首次申请为脏");
        var score = issue.apply("test:lua-value", data(Map.of("ref", ref, "key", "score")));
        var other = issue.apply("test:lua-value", data(Map.of("ref", ref, "key", "other")));
        check(await(score.get("read", null)).values().isEmpty() && await(other.get("read", null)).values().isEmpty(),
                "私有值首次读取应为空");
        set(ref, 20);
        check(dirty(score) && !dirty(other), "按键监听误通知了其他字段");
        check(await(score.get("read", null)).get("number").orElseThrow().toJava(Long.class) == 20 && !dirty(score),
                "私有值读取未刷新置净");
        check(dirty(handle) && ref(handle) == ref && !dirty(handle), "私有值变化或重读置净失败");
        var input = await(issue.apply("command_system", data(Map.of("request", "lua-check/args.json"))).get("read", null));
        var args = List.of(input.get("number").orElseThrow(), input.get("nil").orElseThrow());
        var first = ref.call("park", args);
        var second = ref.call(List.of("left", "shared"), "park", args);
        var frames = ref.getFrames();
        check(frames.size() == 2 && frames.stream().allMatch(frame -> frame.getRef() == ref), "帧归属错误");
        for (var type : List.of(luaRef.class, LuaFrame.class, LuaFunction.class, ref.getClass(), frames.getFirst().getClass())) {
            for (var method : type.getMethods())
                check(!method.toGenericString().contains("CommandFrame"), "公开了指令帧 " + method);
        }
        for (String format : List.of("direct", "nested")) {
            var probe = issue.apply("test:command-frame", null);
            var result = await(probe.get("read", data(Map.of("format", format))));
            check("INVALID_RESULT".equals(text(result, "errorCode")) && result.values().size() == 1,
                    "数据桥返回了指令帧 " + format);
        }
        check(!first.toCompletableFuture().isDone() && !second.toCompletableFuture().isDone(), "宿主尚未回包时调用提前结束");
        check(!frames.getFirst().getCallId().equals(frames.getLast().getCallId()), "帧 ID 重复");
        try { frames.clear(); throw new AssertionError("允许修改帧列表"); }
        catch (UnsupportedOperationException expected) { }
        check(!await(ref.cancel(UUID.randomUUID())), "取消了不存在的帧");
        check(await(ref.cancel(frames.getFirst().getCallId())) && !await(ref.cancel(frames.getFirst().getCallId()))
                && failed(first) instanceof CancellationException && ref.getFrames().size() == 1, "取消重复或影响其他帧");
        check(await(ref.cancel(frames.getLast().getCallId())) && failed(second) instanceof CancellationException,
                "未取消最后一帧");
        System.gc();
        check(!ref.isDestroyed() && number(ref) == 20 && ref(handle) == ref, "外部仍持有时自动销毁了 Ref");
        check(failed(ref.call(List.of("bad"), "test", List.of())).getMessage().equals("bad") && ref.getFrames().isEmpty(),
                "无效别名产生了帧");
        var next = ref.call("park", List.of());
        var replacement = ref(open(OTHER, "active", luaRef.Creation.MANUAL));
        check(dirty(score) && dirty(other), "旧实例销毁时应通知所有私有值读取者");
        check(ref.isDestroyed() && failed(next).getMessage().equals("luaRef已销毁")
                && replacement.getFrames().isEmpty() && await(replacement.get("score")).isEmpty(), "换路径复用了旧状态");
        var cancelled = replacement.call("park", List.of());
        await(replacement.destroy());
        check(replacement.isDestroyed() && failed(cancelled).getMessage().equals("luaRef已销毁"), "显式销毁未结束帧");
    }

    private void code() {
        check(issue.apply("lua_instance", data(Map.of("path", "../private.lua"))).getBridges().isEmpty(), "接受越界入口");
        check(issue.apply("lua_instance", data(Map.of("path", "lua-check/args.json"))).getBridges().isEmpty(), "接受非 Lua 入口");
        error(open("lua-check/loop.lua", null, null), "LUA_IMPORT_CYCLE");
        error(open("lua-check/missing.lua", null, null), "FILE_NOT_FOUND");
        var handle = open(MAIN, "reload", null);
        var original = ref(handle);
        set(original, 31);
        var previous = original.call(List.of("left", "shared"), "heldValue", List.of());
        parked("version");
        var before = original.getFrames();
        check(ref(handle) == original && !dirty(handle), "初次代码页不稳定");
        write("common.lua", "function value( broken");
        waitDirty(handle);
        var problem = failed(original.call("main", List.of()));
        check(problem.getMessage().contains("common.lua") && original.getFrames().equals(before)
                && number(original) == 31 && !previous.toCompletableFuture().isDone(), "编译失败回退到旧代码或损坏原帧");
        check(ref(handle) == original && dirty(handle), "重取旧实例应保留脏状态");
        error(open(MAIN, "invalid-new", null), "LUA_COMPILE_ERROR");
        var dependency = issue.apply("file_web", data(Map.of("root", MAIN)));
        check(await(dependency.get("read", null)).get("root").isPresent(), "缺少待修复的文件网");
        write("common.lua", "function value() return 2 end function park() gate.park() end");
        waitDirty(dependency);
        var recovered = original.call(List.of("left", "shared"), "value", List.of());
        check("unknown".equals(failed(original.call(List.of("unknown"), "main", List.of())).getMessage()),
                "文件修复后没有通过原 Ref 重新解析别名");
        check(value(recovered) == 2 && original.getFrames().equals(before), "新帧未使用新代码或影响了旧帧");
        check(signal("release", "version") && value(previous) == 1 && original.getFrames().isEmpty(),
                "旧帧没有从原版本继续执行");
        check(ref(handle) == original && number(original) == 31 && !dirty(handle), "热更新没有保留 Ref");
    }

    private static List<ValueContainer> args(Object... arguments) {
        var result = new ArrayList<ValueContainer>();
        for (var item : arguments) result.add(data(Map.of("v", item)).get("v").orElseThrow());
        return List.copyOf(result);
    }

    private static long value(CompletionStage<List<ValueContainer>> result) {
        return await(result).getFirst().toJava(Long.class);
    }

    private luaRef control() {
        if (control == null || control.isDestroyed()) control = ref(open("lua-check/control.lua", "control", null));
        return control;
    }

    private boolean signal(String operation, Object... arguments) {
        return await(control().call(operation, args(arguments))).getFirst().toJava(Boolean.class);
    }

    private void parked(String name) {
        waitFor(() -> signal("waiting", name), "未进入宿主等待 " + name);
    }

    private UUID vm() {
        return UUID.fromString(await(control().call("identity", List.of())).getFirst().toJava(String.class));
    }

    private static void testFrameResults(luaRef ref) {
        check(await(ref.call("empty", List.of())).isEmpty(), "无返回值变成了 nil");
        var onlyNil = await(ref.call("onlyNil", List.of()));
        check(onlyNil.size() == 1 && onlyNil.getFirst().current().isNull(), "显式 nil 未保留");
        var table = await(ref.call("tableResult", List.of()));
        check(table.size() == 1 && table.getFirst().toJava(List.class).size() == 2, "一张 Lua 表错误地展开成多个返回值");
        var reply = await(ref.call("echo", args(7L, 9L)));
        check(reply.size() == 4 && reply.getFirst().toJava(Long.class) == 7 && reply.get(1).current().isNull()
                && reply.get(2).toJava(Long.class) == 9 && reply.getLast().current().isNull(), "异步多值计算错误");
        check(failed(ref.call("missing", List.of())).getMessage().contains("missing"), "未报告函数缺失");
        check(failed(ref.call("errorAfterWait", List.of())).getMessage().contains("宿主失败"), "异步宿主错误丢失");
        check(value(ref.call("caught", List.of())) == 99, "Lua pcall 无法接收宿主错误");
        check(value(ref.call("early", List.of())) == 64, "片段退出前已收到的回包未正确唤醒");
        var chain = ref.call("echo", args(5L, 7L)).thenCompose(values ->
                ref.call("echo", List.of(values.get(2), values.getFirst())));
        check(value(chain) == 7, "异步结果不能串接同一 Ref 的下一次调用");
        check(ref.getFrames().isEmpty(), "已完成和失败的帧未从 Ref 移除");
    }

    private void execution(luaRef ref) {
        testFrameResults(ref);
        set(ref, 0);
        var score = issue.apply("test:lua-value", data(Map.of("ref", ref, "key", "score")));
        await(score.get("read", null));
        var first = ref.call("waitSum", List.of());
        parked("sum");
        waitFor(() -> dirty(score), "脚本修改表内字段后未置脏");
        check(number(ref) == 1 && !first.toCompletableFuture().isDone(), "挂起边界未发布私有值");
        check(value(ref.call("add", List.of())) == 2 && number(ref) == 2, "挂起阻塞同一 Ref 的其他帧");
        check(!signal("release", "sum", 0L), "重复回包被接收");
        check(value(first) == 42 && ref.getFrames().isEmpty(), "唤醒后丢失局部变量或读到了挂起前的私有值");
        var change = ref.call("waitJava", List.of());
        parked("java");
        set(ref, 91);
        check(signal("release", "java") && value(change) == 91, "暂停时 Java 写入被旧工作副本覆盖");
        var token = UUID.randomUUID().toString();
        var barrier = issue.apply("test:lua-worker", data(Map.of("token", token)));
        var conflict = ref.call("conflict", args(token));
        try {
            await(barrier.get("read", null));
            set(ref, 101);
        } finally {
            await(barrier.get("release", null));
        }
        check(failed(conflict).getMessage().contains("私有字段") && number(ref) == 101,
                "旧片段覆盖了执行期间由 Java 替换的字段");

        var busy = ref.call("busy", List.of());
        waitFor(() -> await(ref.get("entered")).isPresent(), "长循环没有在时间片结束时交还执行权");
        check(value(ref.call("stopLoop", List.of())) == 1 && value(busy) == 22, "长循环阻塞同一 Ref 的就绪帧");
        var blocked = ref.call("spin", List.of());
        waitFor(() -> await(ref.get("spinning")).isPresent(), "循环未启动");
        check(await(ref.cancel(ref.getFrames().getFirst().getCallId())) && failed(blocked) instanceof CancellationException,
                "未能取消持续计算的帧");
        check(value(ref.call("caught", List.of())) == 99, "取消后没有交还执行权");

        var increments = IntStream.range(0, 100).mapToObj(i -> ref.call("bump", List.of())).toList();
        var outputs = increments.stream().map(LuaHandleScenario::value).sorted().toList();
        check(outputs.equals(java.util.stream.LongStream.rangeClosed(1, 100).boxed().toList())
                && await(ref.get("count")).orElseThrow().toJava(Long.class) == 100,
                "同一 Ref 并发执行覆盖了私有计数器");
        for (boolean destroy : List.of(false, true)) {
            var victim = ref(open(KERNEL, "late-reply", null));
            var pending = victim.call("late", List.of());
            parked("late");
            var frame = victim.getFrames().getFirst();
            if (destroy) await(victim.destroy());
            else check(await(victim.cancel(frame.getCallId())), "不能取消挂起的调用");
            var error = failed(pending);
            check(destroy ? "luaRef已销毁".equals(error.getMessage()) : error instanceof CancellationException,
                    "取消或销毁的返回结果错误");
            check(signal("release", "late") && victim.getFrames().isEmpty()
                    && (destroy || await(victim.get("unexpected")).isEmpty()), "迟到回包唤醒了旧调用");
        }
    }

    /** 留一条能推进任务的工作线程。B 只能排在 A 的第一轮之后，不能被 A 的后续 99 帧挤到队尾。 */
    private void fairTurns() {
        int width = (int) value(control().call("capacity", List.of()));
        var gates = new ArrayList<DataHandle>();
        var holders = new ArrayList<CompletionStage<List<ValueContainer>>>();
        var a = ref(open(KERNEL, "fair-a", null));
        var b = ref(open(KERNEL, "fair-b", null));
        try {
            for (int i = 0; i < width; i++) {
                var token = UUID.randomUUID().toString();
                var gate = issue.apply("test:lua-worker", data(Map.of("token", token)));
                gates.add(gate);
                holders.add(ref(open(KERNEL, "holder-" + i, null)).call("block", args(token)));
                check(await(gate.get("read", null)).values().isEmpty(), "未能控制工作线程");
            }
            var many = IntStream.range(0, 100).mapToObj(i -> a.call("order", List.of())).toList();
            var one = b.call("order", List.of());
            check(a.getFrames().size() == 100 && b.getFrames().size() == 1, "排队帧未在正确 Ref 上登记");
            await(gates.getFirst().get("release", null));
            check(value(many.getFirst()) == 1 && value(one) == 2, "B 没有在 A 首次让出后取得执行权");
            for (int i = 1; i < many.size(); i++) check(value(many.get(i)) == i + 2L, "同一 Ref 队列乱序");
        } finally {
            for (var gate : gates) await(gate.get("release", null));
        }
        holders.forEach(LuaHandleScenario::await);
    }

    private void pages() {
        write("lib/x.lua", "count = 10 function bump() count = count + 1 return count end");
        write("lib/y.lua", "count = 20 function bump() count = count + 1 return count end");
        write("pages.lua", """
                import lib/x.lua as x
                import lib/x.lua as same
                import lib/y.lua as y
                count = 30
                function readAll()
                    count = count + 1
                    return x.bump(), y.bump(), same.bump(), count
                end
                """);
        var ref = ref(open("lua-check/pages.lua", "page-values", null));
        var values = await(ref.call("readAll", List.of()));
        check(values.stream().map(v -> v.toJava(Long.class)).toList().equals(List.of(11L, 21L, 12L, 31L)),
                "不同代码页同名私有值相互覆盖或相同依赖未共用状态");
        check(value(ref.call(List.of("same"), "bump", List.of())) == 13
                && value(ref.call(List.of("y"), "bump", List.of())) == 22
                && await(ref.get("count")).orElseThrow().toJava(Long.class) == 31, "跨帧或别名路径的私有值错误");
        var other = ref(open("lua-check/pages.lua", "other-pages", null));
        check(value(other.call(List.of("x"), "bump", List.of())) == 11, "子页私有值泄漏到另一个 Ref");
    }

    private void kernel(LuaHandleScenario peer) {
        write("lib/offset.lua", "function add(a, b) return a + b end");
        write("kernel.lua", """
                import lib/offset.lua as helper
                local counter = 0
                local stats = { value = 0 }
                local alias = stats
                function parallel()
                    local id, sum = score.number, 0
                    for i = 1, 128 do
                        local owner, gap, n, tail = isolation.pause(id, nil, i, nil)
                        assert(owner == id and n == i and gap == nil and tail == nil)
                        sum = sum + n
                    end
                    return id, nil, helper.add(sum, id), nil
                end
                function increment()
                    counter = counter + 1
                    stats.value = stats.value + 1
                    assert(counter == alias.value)
                    return counter
                end
                function rollback()
                    counter = 300
                    alias.value = 700
                    error("rollback")
                end
                function exhaust()
                    alias.value = 1000
                    while true do counter = counter + 1 end
                end
                function empty() end
                function onlyNil() return nil end
                function tableResult() return {7, 9} end
                function echo(a, b) return gate.later(a, nil, b, nil) end
                function early()
                    local n = 0
                    for i = 1, 64 do n = n + gate.early(1) end
                    return n
                end
                function errorAfterWait() return gate.fail() end
                function caught()
                    local ok, err = pcall(gate.fail)
                    assert(not ok)
                    return 99
                end
                function waitSum()
                    local saved = 40
                    score.number = 1
                    assert(gate.hold("sum") == saved)
                    return saved + score.number
                end
                function add()
                    assert(gate.release("sum", 40))
                    score.number = score.number + 1
                    return score.number
                end
                function conflict(token) score.number = 1000 gate.block(token) end
                function waitJava()
                    local old = score.number
                    gate.hold("java")
                    assert(old == 2)
                    return score.number
                end
                function busy()
                    entered = true
                    while not exitFlag do end
                    return 22
                end
                function stopLoop() exitFlag = true return 1 end
                function spin() spinning = true while true do end end
                function bump() count = (count or 0) + 1 return count end
                function order() return gate.order() end
                function block(token) gate.block(token) end
                function late() gate.hold("late") unexpected = true end
                """);
        kernelId = vm();
        var all = IntStream.range(0, 8).mapToObj(i -> {
            var ref = ref(open(KERNEL, "kernel-" + i, null));
            set(ref, i + 1L);
            return ref;
        }).toList();
        var parallel = all.stream().map(ref -> ref.call("parallel", List.of())).toList();
        for (int i = 0; i < all.size(); i++) {
            var reply = await(parallel.get(i));
            check(reply.size() == 4 && reply.getFirst().toJava(Long.class) == i + 1L
                    && reply.get(1).current().isNull() && reply.get(2).toJava(Long.class) == (128 * 129 / 2 + i + 1L)
                    && reply.get(3).current().isNull(), "跨线程恢复后局部变量、导入或 nil 位置错误");
        }
        var increments = all.stream().map(ref -> ref.call("increment", List.of())).toList();
        check(increments.stream().map(LuaHandleScenario::value).sorted().toList()
                .equals(java.util.stream.LongStream.rangeClosed(1, 8).boxed().toList()), "共享上值并发写入错误");
        var ref = all.getFirst();
        check(failed(ref.call("rollback", List.of())).getMessage().contains("rollback"), "共享操作未返回异常");
        check(failed(ref.call("exhaust", List.of())).getMessage().contains("超出执行限额"), "共享段超限未拒绝");
        check(value(ref.call("increment", List.of())) == 9, "串行操作失败没有恢复共享上值");
        write("via.lua", "import kernel.lua as core\nfunction forward() return core.increment() end");
        check(value(ref(open("lua-check/via.lua", "via", null)).call("forward", List.of())) == 10,
                "同一账号通过新根访问同一页时重复初始化");
        execution(ref);
        pages();
        fairTurns();
        write("中文.lua", """
                return { ["测试"] = function()
                    assert(io == nil and os == nil and debug == nil and load == nil and package == nil)
                    assert(not pcall(function() math.abs = nil end))
                    assert(type(isolation) == "table" and not pcall(function() isolation() end))
                    assert(type(probeSingle) == "table" and type(probeSingle["function"]) == "function")
                    assert(probe["function"] == nil and probe.obsolete == nil and probe.second == nil)
                    assert(type(probe.renamed) == "function")
                    local name, gap, value, tail = isolation["function"]("中文", nil, math.abs(-42), nil)
                    return isolation["回显"](name, gap, {["数值"] = value}, tail)
                end }
                """);
        var text = await(ref(open("lua-check/中文.lua", "unicode", null)).call("测试", List.of()));
        check(text.size() == 4 && "中文".equals(text.getFirst().toJava(String.class)) && text.get(1).current().isNull()
                && text.get(2).toJava(DataObject.class).get("数值").orElseThrow().toJava(Long.class) == 42
                && text.getLast().current().isNull(), "中文代码页、表字段名或返回值损坏");
        write("禁止顶层调用.lua", "isolation.pause()\nfunction main() return 1 end");
        var reason = failed(ref(open("lua-check/禁止顶层调用.lua", "bad-init", null)).call("main", List.of())).getMessage();
        check(reason.contains("禁止顶层调用.lua") && reason.contains("顶层初始化不能调用宿主"),
                "顶层失败未保留路径及原始诊断 " + reason);
        if (peer != null) {
            var second = ref(peer.open(KERNEL, "kernel-0", null));
            check(value(second.call("increment", List.of())) == 1 && kernelId.equals(peer.vm()),
                    "两名玩家未共用本端核心或共用了可变上值");
        }
    }

    private DataHandle file(String name) {
        return issue.apply("command_system", data(Map.of("request", "lua-check/" + name)));
    }

    private static long reads(DataHandle count) {
        return await(count.get("read", null)).get("reads").orElseThrow().toJava(Long.class);
    }

    private DataHandle counter(String dir) {
        write(dir + "/count.lua", "return 0");
        write(dir + "/resume.lua", "return true");
        return file(dir + "/count.lua");
    }

    private void resume(String dir) {
        check(await(file(dir + "/resume.lua").get("read", null)).get("content").isPresent(), "未放行 " + dir);
    }

    private void lazyRefresh(LuaHandleScenario peer) {
        write("lazy.lua", "import lib/paused.lua as lib\nreturn lib");
        write("lib/paused.lua", "import ../common.lua as prior\nreturn prior");
        var count = counter("lib");
        String path = "lua-check/lazy.lua";
        var handle = open(path, "lazy", null);
        var ref = ref(handle);
        var other = peer == null ? ref(open(path, "other", null)) : ref(peer.open(path, "lazy", null));
        var disposable = ref(open(path, "drop", null));
        // Ref 的帧和私有值也会置脏。先单独订阅文件网，避免把旧帧启动当成依赖变更。
        var web = issue.apply("file_web", data(Map.of("root", path)));
        check(await(web.get("read", null)).get("root").isPresent() && !dirty(web), "缺少初始文件网");
        var prior = ref.call(List.of("lib", "prior"), "park", List.of());
        var oldId = ref.getFrames().getFirst().getCallId();
        check(ref(handle) == ref && !dirty(handle), "置脏前的调用未登记");
        write("lib/paused.lua", "-- pause\nimport ../common.lua as fresh\nreturn fresh");
        waitDirty(web);
        waitDirty(handle);
        set(ref, 73);
        check(number(ref) == 73, "文件网置脏后私有值丢失");
        check(ref(handle) == ref && dirty(handle), "重取 Ref 时丢失待刷新状态");
        check(reads(count) == 0, "没有新帧时提前读取了代码");
        var next = ref.call(List.of("lib", "fresh"), "value", List.of());
        waitFor(() -> reads(count) == 1, "首帧未触发文件刷新");
        var removedAlias = ref.call(List.of("lib", "prior"), "value", List.of());
        var concurrent = other.call(List.of("lib", "fresh"), "value", List.of());
        var otherAlias = other.call(List.of("lib", "prior"), "value", List.of());
        try {
            var cancelled = ref.call("main", List.of());
            var queued = ref.getFrames();
            check(queued.size() == 4 && await(ref.cancel(queued.getLast().getCallId()))
                    && failed(cancelled) instanceof CancellationException, "等待刷新时不能单独取消");
            var discarded = disposable.call("main", List.of());
            await(disposable.destroy());
            check("luaRef已销毁".equals(failed(discarded).getMessage()), "等待刷新时销毁未结束调用");
            set(ref, 74);
            check(number(ref) == 74 && await(other.get("score")).isEmpty(), "刷新阻塞私有数据或隔离失败");
        } finally {
            resume("lib");
        }
        check("prior".equals(failed(removedAlias).getMessage()) && "prior".equals(failed(otherAlias).getMessage()),
                "新调用仍在旧版本中解析已移除的别名");
        check(value(next) == 2 && value(concurrent) == 2 && other.getFrames().isEmpty(),
                "刷新后未绑定新别名");
        var frames = ref.getFrames();
        check(frames.size() == 1 && frames.getFirst().getCallId().equals(oldId)
                && disposable.getFrames().isEmpty() && !prior.toCompletableFuture().isDone(),
                "刷新影响既有帧或复活取消帧");
        check(ref(handle) == ref && !dirty(handle) && reads(count) == 1 && number(ref) == 74,
                "并发刷新没有复用新版本或丢失私有状态");
        await(ref.destroy());
        await(other.destroy());
    }

    private void editedDuringRefresh() {
        var count = counter("race");
        write("race/entry.lua", "import paused.lua as old\nreturn old");
        write("race/paused.lua", "function run() return 1 end");
        var handle = open("lua-check/race/entry.lua", "race", null);
        var ref = ref(handle);
        var root = file("race/entry.lua");
        await(root.get("read", null));
        write("race/paused.lua", "-- pause\nfunction run() return 2 end");
        waitDirty(handle);
        var latest = ref.call(List.of("latest"), "run", List.of());
        var old = ref.call(List.of("old"), "run", List.of());
        try {
            waitFor(() -> reads(count) == 1, "未进入依赖刷新");
            write("race/entry.lua", "import paused.lua as latest\nreturn latest");
            waitDirty(root);
        } finally {
            resume("race");
        }
        check("old".equals(failed(old).getMessage()) && value(latest) == 2 && ref.getFrames().isEmpty(), "使用了刷新期间已过期的版本");
        // 不重读 lua_instance，继续在原 Ref 上检查第二次变化。
        await(root.get("read", null));
        write("race/entry.lua", "import paused.lua as finalName\nreturn finalName");
        waitDirty(root);
        var current = ref.call(List.of("finalName"), "run", List.of());
        check("latest".equals(failed(ref.call(List.of("latest"), "run", List.of())).getMessage())
                && value(current) == 2 && ref.getFrames().isEmpty(), "刷新后丢失下一轮监听");
        await(ref.destroy());
    }

    CompletableFuture<Void> disconnectDuringRefresh(LuaHandleScenario peer, Callable<CompletableFuture<Void>> logout) {
        return CompletableFuture.runAsync(() -> {
            var script = ref(open("lua-check/commands.lua", "commands", null));
            var late = script.call("send", args("lua-check hold"));
            waitFor(() -> exec(script, "lua-check pending").get("waiting").orElseThrow().toJava(Boolean.class),
                    "登出前指令未挂起");
            var revoked = script.call("afterLogout", List.of());
            parked("logout-command");
            var count = counter("logout");
            write("logout/paused.lua", "return 1");
            var handle = open("lua-check/logout/paused.lua", "logout", null);
            var ref = ref(handle);
            write("logout/paused.lua", "-- pause\nreturn 2");
            waitDirty(handle);
            var pending = ref.call("main", List.of());
            try {
                waitFor(() -> reads(count) == 1, "登出前未进入文件读取");
                await(logout.call());
            } catch (Exception failure) {
                throw new CompletionException(failure);
            } finally {
                peer.resume("logout");
            }
            var peerScript = ref(peer.open("lua-check/commands.lua", "commands", null));
            check(exec(peerScript, "lua-check release").get("released").orElseThrow().toJava(Boolean.class),
                    "未完成原玩家已发出的指令");
            var reply = result(late);
            check(reply.values().size() == 1 && Set.of("REAPPLY", "DISCONNECTED").contains(text(reply, "errorCode")),
                    "玩家登出后脚本收到了失效会话的指令数据");
            check(peer.signal("release", "logout-command"), "未唤醒登出前调用");
            denied(result(revoked), "REAPPLY");
            check(ref.isDestroyed() && "Lua 授权已失效".equals(failed(pending).getMessage()),
                    "退出账号后迟到的刷新仍能创建帧");
        }, Thread::startVirtualThread);
    }

    private void concurrentFrames() {
        var ref = ref(open(MAIN, "several", null));
        var pending = java.util.stream.IntStream.range(0, 8)
                .mapToObj(i -> CompletableFuture.supplyAsync(() -> ref.call("park", List.of()), Thread::startVirtualThread))
                .toList().stream().map(CompletableFuture::join).toList();
        var frames = ref.getFrames();
        check(frames.size() == 8 && frames.stream().map(f -> f.getCallId()).distinct().count() == 8,
                "并发登记丢失帧或重复调用编号");
        var outcomes = frames.stream().map(frame -> CompletableFuture.supplyAsync(() ->
                await(ref.cancel(frame.getCallId())), Thread::startVirtualThread)).toList();
        var destroy = CompletableFuture.runAsync(() -> await(ref.destroy()), Thread::startVirtualThread);
        long cancelled = outcomes.stream().map(CompletableFuture::join).filter(Boolean::booleanValue).count();
        await(destroy);
        long delivered = 0;
        for (var result : pending) {
            Throwable failure = failed(result);
            if (failure instanceof CancellationException) delivered++;
            else check("luaRef已销毁".equals(failure.getMessage()), "销毁和取消同时发生时返回结果错误");
        }
        check(ref.isDestroyed() && ref.getFrames().isEmpty() && delivered == cancelled, "帧取消与销毁结果不一致");
    }

    private static void invalidTable(LuaPrivateFunctionTable table) {
        try { table.get("private.value"); throw new AssertionError("失效的 Ref 仍能读函数表"); }
        catch (IllegalStateException expected) {}
        try { table.put("private.value", CompletableFuture::completedStage); throw new AssertionError("失效表可写"); }
        catch (IllegalStateException expected) {}
    }

    private void privateFunctions(LuaHandleScenario peer) {
        write("lib/private.lua", """
                local public = gate.later
                function get(n)
                    return private.math.value(public(n))
                end
                function suspended()
                    local saved = private.math.value
                    local result = private.wait()
                    return result, saved(2), private.math.value(3)
                end
                function removed()
                    local saved = private.math.value
                    private.wait()
                    return pcall(saved, 4)
                end
                """);
        write("bindings.lua", """
                import lib/private.lua as child
                function nested(n) return child.get(n) end
                function pause() return child.suspended() end
                function absent() return private == nil and gate.mine == nil end
                function mixed()
                    assert(not pcall(function() private.math.value = nil end))
                    return gate.mine(5) + gate.later(2)
                end
                function protectedCall() return pcall(private.fail) end
                function standard() return math.abs(-3) + math.extra(4) end
                """);
        var aHandle = open("lua-check/bindings.lua", "bindings-a", null);
        var aData = readRef(aHandle);
        var a = aData.get("ref").orElseThrow().toJava(luaRef.class);
        var first = functions(aData);
        var bData = readRef(open("lua-check/bindings.lua", "bindings-b", null));
        var b = bData.get("ref").orElseThrow().toJava(luaRef.class);
        var second = functions(bData);
        check(first != second && first == functions(readRef(aHandle)), "函数表身份错误");
        check(first.get("gate.later").isEmpty(), "私有函数表返回了公共宿主");
        LuaFunction add = inputs -> CompletableFuture.completedStage(args(inputs.getFirst().toJava(Long.class) + 100));
        first.put("private.math.value", add);
        first.put("gate.mine", add);
        first.put("math.extra", add);
        check(value(a.call("standard", List.of())) == 107, "扩展标准库同名组后丢失标准函数");
        check(first.get("private.math.value").orElseThrow() == add, "私有函数未按原引用登记");
        for (String bad : List.of("name", "group.", ".test", "a..x", "a. x", "private.math", "gate.later.sub")) {
            try { first.put(bad, add); throw new AssertionError("接受了非法函数键 " + bad); }
            catch (IllegalArgumentException expected) {}
        }
        check(await(b.call("absent", List.of())).getFirst().toJava(Boolean.class), "私有声明泄漏到其他 Ref");
        if (peer != null) {
            var sameId = ref(peer.open("lua-check/bindings.lua", "bindings-a", null));
            check(await(sameId.call("absent", List.of())).getFirst().toJava(Boolean.class), "同 ID 跨账号泄漏私有函数");
        }
        second.put("private.math.value", inputs -> CompletableFuture.completedStage(args(inputs.getFirst().toJava(Long.class) + 200)));
        var left = a.call("nested", args(1L));
        var right = b.call("nested", args(1L));
        check(value(left) == 101 && value(right) == 201
                && value(a.call(List.of("child"), "get", args(9L))) == 109, "跨页函数没有沿用原 Ref");
        check(value(a.call("mixed", List.of())) == 107, "私有方法遮挡了同组公共方法");
        first.put("gate.later", add);
        check(value(a.call("mixed", List.of())) == 207 && value(a.call("nested", args(1L))) == 201
                && value(b.call("nested", args(1L))) == 201, "同名私有覆盖或缓存的宿主别名错误");
        check(first.remove("gate.later") && !first.remove("gate.later") && value(a.call("mixed", List.of())) == 107,
                "移除后公共函数未恢复");

        var held = new CompletableFuture<List<ValueContainer>>();
        var entered = new CompletableFuture<Void>();
        first.put("private.wait", input -> { entered.complete(null); return held; });
        var paused = a.call("pause", List.of());
        await(entered);
        first.remove("private.wait");
        first.put("private.math.value", input -> CompletableFuture.completedStage(args(300L)));
        check(value(a.call("nested", args(1L))) == 300 && !paused.toCompletableFuture().isDone(),
                "同一个 Ref 的挂起帧阻塞了新调用");
        held.complete(args(42L));
        var reply = await(paused);
        check(reply.size() == 3 && reply.get(0).toJava(Long.class) == 42 && reply.get(1).toJava(Long.class) == 300
                && reply.get(2).toJava(Long.class) == 300, "原回包和恢复后的函数绑定不一致");
        first.put("private.fail", input -> CompletableFuture.failedStage(new IllegalArgumentException("test failure")));
        check(!await(a.call("protectedCall", List.of())).getFirst().toJava(Boolean.class), "私有函数异常未进入 pcall");
        var waiting = new CompletableFuture<Void>();
        var resume = new CompletableFuture<List<ValueContainer>>();
        first.put("private.wait", input -> { waiting.complete(null); return resume; });
        var removed = a.call(List.of("child"), "removed", List.of());
        await(waiting);
        first.remove("private.math.value");
        resume.complete(List.of());
        check(!await(removed).getFirst().toJava(Boolean.class), "已移除的私有函数仍可通过旧别名调用");
        first.remove("private.wait");
        first.remove("private.fail");
        first.remove("gate.mine");
        check(await(a.call("absent", List.of())).getFirst().toJava(Boolean.class), "空函数组仍对脚本可见");
        first.put("private.math.value", add);
        check(functions(readRef(aHandle)) == first, "重取相同 Ref 时丢失函数绑定");
        write("lib/private.lua", "function get(n) return private.math.value(n) + 1 end");
        waitDirty(aHandle);
        check(value(a.call("nested", args(1L))) == 102 && value(b.call("nested", args(1L))) == 202,
                "代码页热更新后私有函数绑定丢失或串用");
        await(a.destroy());
        invalidTable(first);
        ref(open(OTHER, "bindings-b", null));
        invalidTable(second);
    }

    private void functions(boolean client, long previous) {
        var gate = issue.apply("test:lua-functions", null);
        var status = await(gate.get("read", null));
        check(status.get("declared").orElseThrow().toJava(Boolean.class)
                && status.get("client").orElseThrow().toJava(Boolean.class) == client
                && status.get("clientChoice").orElseThrow().toJava(Boolean.class) == client
                && status.get("commonChoice").orElseThrow().toJava(Boolean.class) != client
                && status.get("reused").orElseThrow().toJava(Boolean.class), "函数组声明、端别或绑定复用错误");
        check(status.get("beforeGroup").orElseThrow().toJava(Long.class) == previous
                && status.get("beforeDirect").orElseThrow().toJava(Long.class) == previous
                && status.get("groups").orElseThrow().toJava(Long.class) == previous + 1
                && status.get("direct").orElseThrow().toJava(Long.class) == previous + 1, "函数未按端懒加载");
    }

    private void htmlPage() {
        write("ui/main.html", """
                <style>div { color: red; }</style>
                <import path="other.html" as="Child"/>
                <import path="actions.lua" as="events"/>
                <lua src="lib/include.lua"/>
                <lua>
                  import extra.lua as extra
                  local base = 7
                  function step() count = (count or 0) + 1 return count end
                  return { total = function() return base + extra.read() + events.read() + shared() end }
                </lua>
                <template><Child/><div onclick:="step()" title:="count"/></template>
                """);
        write("ui/other.html", "<import path='main.html' as='main'/><lua>not valid lua!</lua>");
        write("ui/actions.lua", "function read() return 3 end");
        write("ui/extra.lua", "function read() return 5 end");
        write("ui/lib/include.lua", "import value.lua as inner\nfunction shared() return inner.read() end");
        write("ui/lib/value.lua", "function read() return 2 end");
        var handle = open("lua-check/ui/main.html", "html-source", null);
        var first = ref(handle);
        var second = ref(open("lua-check/ui/./main.html", null, luaRef.Creation.AUTOMATIC));
        check(first != second && first.getPath().equals("lua-check/ui/main.html")
                && value(first.call("total", List.of())) == 17
                && value(first.call(List.of("events"), "read", List.of())) == 3,
                "HTML 入口混入了模板依赖，或别名、相对路径和导出表错误");
        check(value(first.call("step", List.of())) == 1 && value(first.call("step", List.of())) == 2
                && value(second.call("step", List.of())) == 1, "HTML 两个 Ref 共用了私有值");
        check(ref(handle) == first && !dirty(handle), "HTML 入口不能按原 ID 复用");
        write("ui/extra.lua", "function read() return 8 end");
        waitDirty(handle);
        check(value(first.call("total", List.of())) == 20 && value(first.call("step", List.of())) == 3,
                "HTML 依赖刷新失败或重置了 Ref");
        error(open("lua-check/ui/other.html", null, null), "LUA_COMPILE_ERROR");
        await(first.destroy());
        await(second.destroy());
    }

    CompletableFuture<Void> run(LuaHandleScenario peer) {
        return CompletableFuture.runAsync(() -> {
            write("commands.lua", """
                    function database()
                        local value = db.read("test:build-request", "read", {request = "query.lua"})
                        value.remote = db.remote ~= nil
                        return value
                    end
                    function send(...) return command.exec(...) end
                    function delayed(text)
                        local input = gate.later(text)
                        return command.exec(input)
                    end
                    function lastTwo(text)
                        local first = command.exec(text)
                        assert(first.actor)
                        return command.exec(text)
                    end
                    function orphan()
                        gate.hold('orphan')
                        orphanReply = command.exec('lua-check who').errorCode or 'opened'
                    end
                    function afterLogout()
                        gate.hold('logout-command')
                        return command.exec('lua-check who')
                    end
                    """);
            write("main.lua", """
                    import lib/a.lua as left
                    import lib/b.lua as right
                    function main() return left.value() end
                    function park(...) return gate.park(...) end
                    function stopping(number, empty)
                        assert(empty == nil)
                        checkpoint = number * 6
                        isolation.stopGate()
                    end
                    function queued(...)
                        assert(select('#', ...) == 2)
                        restoreAuth = command.exec("lua-check who").errorCode or "granted"
                        recovered = (recovered or 0) + 1
                    end
                    """);
            write("control.lua", """
                    function waiting(...) return gate.waiting(...) end
                    function release(...) return gate.release(...) end
                    function identity() return isolation.identity() end
                    function worker() return isolation.worker() end
                    function capacity() return isolation.capacity() end
                    function atStop() return isolation.atStop() end
                    """);
            write("lib/a.lua", """
                    import ../common.lua as shared
                    function value() return shared.value() end
                    function remember() visits = (visits or 0) + 1 return visits end
                    """);
            write("lib/b.lua", "import ../common.lua as another\nfunction value() return another.value() end");
            write("common.lua", "function value() return 1 end function heldValue() gate.hold('version') return 1 end function park() gate.park() end");
            write("other.lua", "function main() return 42 end function park() gate.park() end");
            write("loop.lua", "import loop.lua as loop");
            write("args.json", "{\"number\":7,\"nil\":null}");
            htmlPage();
            references();
            functions(peer == null, 0);
            String side = peer == null ? "CLIENT" : "SERVER";
            check(await(control().call("worker", List.of())).getFirst().toJava(String.class)
                    .startsWith(side + "/CommandSystem-Lua-" + side + "-worker-"), "Lua 工作线程所属逻辑端错误");
            commands(peer == null, false);
            privateFunctions(peer);
            if (peer != null) {
                var secondActor = ref(peer.open("lua-check/commands.lua", "commands", null));
                check(peer.player.toString().equals(text(exec(secondActor, "lua-check who"), "actor")),
                        "同 ID 的另一个玩家串用身份");
            }
            kernel(peer);
            frames();
            concurrentFrames();
            code();
            lazyRefresh(peer);
            editedDuringRefresh();
            oldHandle = open(MAIN, "same-player-id", null);
            old = ref(oldHandle);
            oldFunctions = functions(readRef(oldHandle));
            set(old, 47);
            if (peer != null) {
                second = ref(peer.open(MAIN, "same-player-id", null));
                check(await(second.get("score")).isEmpty(), "不同账号共用私有值");
                set(second, 91);
                check(number(old) == 47 && number(second) == 91, "不同账号共享私有数据");
            }
        }, Thread::startVirtualThread);
    }

    void revoked() {
        check(old.isDestroyed(), "旧绑定还能访问 LuaRef");
        invalidTable(oldFunctions);
        error(oldHandle, "REAPPLY");
        if (second != null) check(!second.isDestroyed() && number(second) == 91, "退出影响另一个账号");
    }

    void savePending(LuaHandleScenario client) {
        functions(false, 1);
        commands(false, true);
        kernelId = vm();
        check(value(ref(open(KERNEL, "server-core", null)).call("increment", List.of())) == 1 && !kernelId.equals(client.kernelId),
                "内置服务端和客户端复用了同一个 VM");
        var handle = open(MAIN, "fixed-auto", luaRef.Creation.AUTOMATIC);
        var automaticData = readRef(handle);
        var automatic = automaticData.get("ref").orElseThrow().toJava(luaRef.class);
        functions(automaticData).put("session.test", CompletableFuture::completedStage);
        write("lib/b.lua", "import ../common.lua as updated\nfunction value() return updated.value() end");
        waitDirty(handle);
        set(automatic, 51);
        var updated = automatic.call(List.of("right", "updated"), "park", List.of());
        var removed = automatic.call(List.of("right", "another"), "value", List.of());
        check("another".equals(failed(removed).getMessage()) && !updated.toCompletableFuture().isDone()
                && automatic.getFrames().size() == 1, "应只保存按新别名绑定的帧");
        autoFrame = automatic.getFrames().getFirst().getCallId();
        var manual = ref(open(MAIN, null, luaRef.Creation.MANUAL));
        generated = manual.getLuaID();
        check(value(manual.call(List.of("left"), "remember", List.of())) == 1, "未初始化待恢复子页状态");
        var arguments = await(issue.apply("command_system", data(Map.of("request", "lua-check/args.json"))).get("read", null));
        var inputs = List.of(arguments.get("number").orElseThrow(), arguments.get("nil").orElseThrow());
        manual.call("stopping", inputs);
        waitFor(() -> signal("atStop"), "未到达关服屏障");
        check(await(manual.get("checkpoint")).isEmpty(), "未到安全点就公布了工作副本");
        set(manual, 52);
        manual.call("queued", inputs);
        manualFrame = manual.getFrames().getFirst().getCallId();
        var idle = ref(open(MAIN, "idle-manual", luaRef.Creation.MANUAL));
        set(idle, 53);
        var pending = idle.call("park", List.of());
        check(await(idle.cancel(idle.getFrames().getFirst().getCallId())) && failed(pending) instanceof CancellationException
                && number(idle) == 53, "手动空闲实例在内存中丢失");
        var replaced = ref(open(MAIN, "replaced-on-disk", null));
        set(replaced, 54);
        var obsolete = replaced.call("park", List.of());
        ref(open(OTHER, "replaced-on-disk", null));
        check(failed(obsolete).getMessage().equals("luaRef已销毁"), "存档前替换没有销毁旧帧");
    }

    void restorePending(boolean cleared) {
        functions(false, cleared ? 3 : 2);
        var previous = kernelId;
        kernelId = vm();
        check(value(ref(open(KERNEL, "server-core", null)).call("increment", List.of())) == 1 && !kernelId.equals(previous),
                "世界重开后沿用旧 VM 或旧闭包");
        var restored = readRef(open(MAIN, "fixed-auto", luaRef.Creation.MANUAL));
        var automatic = restored.get("ref").orElseThrow().toJava(luaRef.class);
        check(functions(restored).get("session.test").isEmpty(), "旧世界的私有函数跨重启复活");
        var manual = ref(open(MAIN, generated, luaRef.Creation.AUTOMATIC));
        var idle = ref(open(MAIN, "idle-manual", null));
        check(await(idle.get("score")).isEmpty() && idle.getFrames().isEmpty(), "空闲手动实例写入世界");
        var replaced = ref(open(MAIN, "replaced-on-disk", null));
        check(replaced.getFrames().isEmpty() && await(replaced.get("score")).isEmpty(), "旧路径的待恢复帧复活");
        if (cleared) {
            check(automatic.getFrames().isEmpty() && manual.getFrames().isEmpty()
                    && await(automatic.get("score")).isEmpty() && await(manual.get("score")).isEmpty(), "已清理的记录被恢复");
            return;
        }
        waitFor(() -> await(manual.get("recovered")).isPresent(), "排队且未运行的帧没有自动恢复");
        check(await(manual.get("recovered")).orElseThrow().toJava(Long.class) == 1 && !signal("atStop"),
                "错误地重放了已开始的宿主或重复启动了排队帧");
        check("FORBIDDEN".equals(await(manual.get("restoreAuth")).orElseThrow().toJava(String.class)),
                "读档帧借用了登录玩家或系统身份");
        check(await(manual.get("checkpoint")).orElseThrow().toJava(Long.class) == 42
                && value(manual.call(List.of("left"), "remember", List.of())) == 2,
                "关服安全点写入或依赖页私有字段丢失");
        check("AUTOMATIC".equals(automatic.getCreation()) && "MANUAL".equals(manual.getCreation())
                && number(automatic) == 51 && number(manual) == 52, "创建来源、ID 和存档条件混淆");
        check(automatic.getFrames().size() == 1 && automatic.getFrames().getFirst().getCallId().equals(autoFrame)
                && manual.getFrames().size() == 1 && manual.getFrames().getFirst().getCallId().equals(manualFrame),
                "恢复后的帧编号或数量错误");
        check(await(automatic.cancel(autoFrame)) && number(automatic) == 51, "恢复后取消未保留私有数据");
        await(manual.destroy());
    }
}

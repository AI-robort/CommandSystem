package org.blackhuhu.commandsystem.database;

import org.blackhuhu.commandsystem.api.subsystem.lua.LuaFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.LuaFunction;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.luaRef;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;

/** 玩家只经已注册的句柄获取实例，业务只使用返回的 luaRef 和只读帧视图。 */
final class LuaHandleScenario {
    private static final Path DIR = Path.of("config/command_system/lua-check");
    private static final String MAIN = "lua-check/main.lua";
    private static final String OTHER = "lua-check/other.lua";
    private final BiFunction<String, DataObject, DataHandle> issue;
    private String generated;
    private UUID manualFrame, autoFrame;
    private luaRef old, second;
    private DataHandle oldHandle;

    LuaHandleScenario(BiFunction<String, DataObject, DataHandle> issue) { this.issue = issue; }

    private static void check(boolean test, String message) {
        if (!test) throw new AssertionError("Lua " + message);
    }

    private static void write(String name, String text) {
        try {
            Files.createDirectories(DIR.resolve("lib"));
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

    private static luaRef ref(DataHandle handle) {
        var output = await(handle.get("read", null));
        if (output.get("errorCode").isPresent())
            throw new AssertionError("Lua 申请失败 " + text(output, "errorCode") + " "
                    + output.get("detail").map(v -> v.toJava(String.class)).orElse(""));
        return output.get("ref").orElseThrow().toJava(luaRef.class);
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
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (!dirty(handle)) {
            check(System.nanoTime() < deadline, "未收到依赖通知");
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
        ref.call("main", List.of());
        return ref.getFrames().getFirst().getCallId();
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
        var first = ref.call("main", args);
        var second = ref.call(List.of("left", "shared"), "value", args);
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
        check(!first.toCompletableFuture().isDone() && !second.toCompletableFuture().isDone(), "后端尚未接入时不应执行");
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
        var next = ref.call("main", List.of());
        var replacement = ref(open(OTHER, "active", luaRef.Creation.MANUAL));
        check(dirty(score) && dirty(other), "旧实例销毁时应通知所有私有值读取者");
        check(ref.isDestroyed() && failed(next).getMessage().equals("luaRef已销毁")
                && replacement.getFrames().isEmpty() && await(replacement.get("score")).isEmpty(), "换路径复用了旧状态");
        var cancelled = replacement.call("main", List.of());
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
        check(ref(handle) == original && !dirty(handle), "初次代码页不稳定");
        write("common.lua", "function value( broken");
        waitDirty(handle);
        error(handle, "LUA_COMPILE_ERROR");
        check(number(original) == 31, "编译失败破坏了私有状态");
        write("common.lua", "function value() return 2 end");
        var dependency = open("lua-check/common.lua", null, null);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (await(dependency.get("read", null)).get("errorCode").isPresent()) {
            check(System.nanoTime() < deadline, "修复的依赖未重新编译");
            try { Thread.sleep(20); }
            catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
        }
        check(ref(handle) == original && number(original) == 31 && !dirty(handle), "热更新没有保留 Ref");
    }

    private void concurrentFrames() {
        var ref = ref(open(MAIN, "several", null));
        var pending = java.util.stream.IntStream.range(0, 8)
                .mapToObj(i -> CompletableFuture.supplyAsync(() -> ref.call("main", List.of()), Thread::startVirtualThread))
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

    private void functions(boolean client, long previous) {
        var gate = issue.apply("test:lua-functions", null);
        var status = await(gate.get("read", null));
        check(status.get("declared").orElseThrow().toJava(Boolean.class)
                && status.get("client").orElseThrow().toJava(Boolean.class) == client
                && status.get("reused").orElseThrow().toJava(Boolean.class), "函数组声明、端别或绑定复用错误");
        check(status.get("beforeGroup").orElseThrow().toJava(Long.class) == previous
                && status.get("beforeDirect").orElseThrow().toJava(Long.class) == previous
                && status.get("groups").orElseThrow().toJava(Long.class) == previous + 1
                && status.get("direct").orElseThrow().toJava(Long.class) == previous + 1, "函数未按端懒加载");
    }

    CompletableFuture<Void> run(LuaHandleScenario peer) {
        return CompletableFuture.runAsync(() -> {
            write("main.lua", "import lib/a.lua as left\nimport lib/b.lua as right\nfunction main() return left.value() end");
            write("lib/a.lua", "import ../common.lua as shared\nfunction value() return shared.value() end");
            write("lib/b.lua", "import ../common.lua as another\nreturn another");
            write("common.lua", "function value() return 1 end");
            write("other.lua", "function main() return 42 end");
            write("loop.lua", "import loop.lua as loop");
            write("args.json", "{\"number\":7,\"nil\":null}");
            references();
            functions(peer == null, 0);
            frames();
            concurrentFrames();
            code();
            oldHandle = open(MAIN, "same-player-id", null);
            old = ref(oldHandle);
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
        error(oldHandle, "REAPPLY");
        if (second != null) check(!second.isDestroyed() && number(second) == 91, "退出影响另一个账号");
    }

    void savePending() {
        functions(false, 1);
        var automatic = ref(open(MAIN, "fixed-auto", luaRef.Creation.AUTOMATIC));
        var manual = ref(open(MAIN, null, luaRef.Creation.MANUAL));
        generated = manual.getLuaID();
        automatic.call(List.of("right", "another"), "value", List.of());
        var arguments = await(issue.apply("command_system", data(Map.of("request", "lua-check/args.json"))).get("read", null));
        manual.call("main", List.of(arguments.get("number").orElseThrow(), arguments.get("nil").orElseThrow()));
        set(automatic, 51);
        set(manual, 52);
        autoFrame = automatic.getFrames().getFirst().getCallId();
        manualFrame = manual.getFrames().getFirst().getCallId();
        var idle = ref(open(MAIN, "idle-manual", luaRef.Creation.MANUAL));
        set(idle, 53);
        var pending = idle.call("main", List.of());
        check(await(idle.cancel(idle.getFrames().getFirst().getCallId())) && failed(pending) instanceof CancellationException
                && number(idle) == 53, "手动空闲实例在内存中丢失");
        var replaced = ref(open(MAIN, "replaced-on-disk", null));
        set(replaced, 54);
        var obsolete = replaced.call("main", List.of());
        ref(open(OTHER, "replaced-on-disk", null));
        check(failed(obsolete).getMessage().equals("luaRef已销毁"), "存档前替换没有销毁旧帧");
    }

    void restorePending(boolean cleared) {
        functions(false, cleared ? 3 : 2);
        var automatic = ref(open(MAIN, "fixed-auto", luaRef.Creation.MANUAL));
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
        check("AUTOMATIC".equals(automatic.getCreation()) && "MANUAL".equals(manual.getCreation())
                && number(automatic) == 51 && number(manual) == 52, "创建来源、ID 和存档条件混淆");
        check(automatic.getFrames().size() == 1 && automatic.getFrames().getFirst().getCallId().equals(autoFrame)
                && manual.getFrames().size() == 1 && manual.getFrames().getFirst().getCallId().equals(manualFrame),
                "恢复后的帧编号或数量错误");
        check(await(automatic.cancel(autoFrame)) && number(automatic) == 51, "恢复后取消未保留私有数据");
        await(manual.destroy());
    }
}

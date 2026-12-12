package org.blackhuhu.commandsystem.subsystem.backend.lua;

import net.minecraft.server.packs.resources.ResourceProvider;
import org.blackhuhu.commandsystem.api.backend.lua.LuaCallable;
import org.blackhuhu.commandsystem.api.backend.lua.LuaExecutor;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.file_web.FileWeb;
import org.blackhuhu.commandsystem.api.database.lua_code_library.*;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.auto_register.file_web.LuaFileNodeFactory;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.file_web.*;
import org.blackhuhu.commandsystem.subsystem.database.lua_code_library.*;
import org.blackhuhu.commandsystem.subsystem.database.server.LuaAccountCheck;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.data_object.DataObjectCodecImpl;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

public final class LuaRuntimeCheck {
    static final DataObjectCodecImpl CODEC = DataObjectTypeRegister.builtins().create();
    private static final String CHILD = """
            n = 1
            t = { score = 2 }
            function bump(x)
                n = n + x
                t.score = t.score + 1
                return n, t.score
            end
            function wait() flow.sleep(1) return n end
            """;

    static DatabaseRegistryImpl open(LuaKernelImpl kernel, Path dir) {
        var database = new DatabaseRegistryImpl();
        database.registerDatabaseMethod(FileWeb.KEY, new ModuleHandle<>(FileWebImpl.class));
        database.registerDatabaseMethod(LuaCodeLibrary.KEY, new ModuleHandle<>(LuaCodeLibraryImpl.class));
        database.attachFileWeb(new FileWebRuntime(dir, () -> ResourceProvider.EMPTY, suffix -> new LuaFileNodeFactory()));
        database.init(CODEC.builder().build());
        database.attachLua(kernel, CODEC);
        return database;
    }

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("lua-check");
        try (var kernel = new LuaKernelImpl()) {
            kernel.bind(Side.CLIENT, CODEC, (db, input) -> CompletableFuture.completedFuture(CODEC.fromMap(Map.of("text", input))));
            kernel.init(CODEC.builder().build());
            check((Object) kernel.state instanceof LuaThreadAccess, "缺少 Cobalt 线程隔离");
            try (var db = open(kernel, dir)) {
                LuaCodeLibrary lib = db.get(LuaCodeLibrary.KEY, LuaCodeLibrary.class).orElseThrow();
                LuaSchedulerCheck.run(kernel, lib, dir);
                pages(dir, kernel, db, lib);
                edges(dir, kernel, db, lib);
                LuaTableCheck.run(kernel, lib, dir);
                LuaLifecycleCheck.run(kernel, lib, dir);
                LuaGuiCheck.run(kernel, db, dir);
                LuaCommandCheck.run(dir);
            }
            LuaHostCheck.clientSave(kernel, CODEC);
            LuaAccountCheck.run();
            System.out.println("LuaRuntimeCheck passed");
        } finally {
            try (var files = Files.walk(dir)) {
                for (Path path : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private static void pages(Path path, LuaKernelImpl kernel, DatabaseRegistryImpl db, LuaCodeLibrary lib) throws Exception {
        Files.writeString(path.resolve("child.lua"), CHILD);
        for (String branch : List.of("a", "b")) Files.writeString(path.resolve(branch + ".lua"), """
                import child.lua as d
                function inc(x) return d.bump(x) end
                function wait() return d.wait() end
                """);
        Files.writeString(path.resolve("root.lua"), """
                import a.lua as left
                import b.lua as right
                function a(x) return left.inc(x) end
                function b(x) return right.inc(x) end
                function sleep() return left.wait() end
                function echo(...) return ... end
                function cmd() return command.exec("hello").text end
                """);
        var page = lib.load("root.lua");
        var old = page.compiled().version();
        check(old.imports().get("left").imports().get("d") == old.imports().get("right").imports().get("d"), "菱形编译重复");
        var files = db.get(FileWeb.KEY, FileWeb.class).orElseThrow();
        var child = files.getNode("child.lua").orElseThrow();
        var num = CODEC.registry().fromJava(3L);
        var nil = CODEC.builder().putNull("null").build().values().get("null");
        try (var ref = page.instantiate(); var other = page.instantiate()) {
            var dirty = new DirtyMarkTransfer();
            var left = ref.rootValue().children().get("left").children().get("d");
            kernel.executor().atBoundary(lib, () -> left.read("t", dirty)).toCompletableFuture().get();
            List<DataValue> result = results(ref.call("a", num));
            check(number(result.get(0)) == 4 && number(result.get(1)) == 3 && dirty.isDirty(), "跨页写入和脏标记");
            check(number(results(ref.call("b", num)).getFirst()) == 4, "导入路径的私有值串用");
            check(number(results(other.call("a", num)).getFirst()) == 4, "Ref 的私有值串用");
            check(results(ref.call("echo", nil, num, nil)).equals(List.of(nil, num, nil)), "nil 的位置丢失");
            check(CODEC.registry().toJava(results(ref.call("cmd")).getFirst(), String.class).equals("hello"), "指令桥");
            var paused = ref.call("sleep");
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (kernel.executor().state(paused) != LuaExecutor.State.SUSPENDED) {
                if (System.nanoTime() > deadline) throw new AssertionError("跨页挂起超时 " + kernel.executor().state(paused));
                Thread.sleep(1);
            }
            var queued = ref.call("a", num);
            check(kernel.executor().state(queued) == LuaExecutor.State.QUEUED, "挂起的 Ref 提前运行了下一次调用");
            Files.writeString(path.resolve("child.lua"), "syntax error !");
            child.retryReload();
            check(page.checkUpdate() == LuaCodeLibrary.UpdateResult.FAILED && page.compiled().version() == old, "编译错误污染当前版本");
            Files.writeString(path.resolve("child.lua"), CHILD.replace("return n end", "return n+10 end").replace("n + x", "n + x*2"));
            child.retryReload();
            check(page.checkUpdate() == LuaCodeLibrary.UpdateResult.UPDATED, "未刷新依赖");
            var fresh = page.compiled().version();
            check(old != fresh && old.sourceStamp().same(fresh.sourceStamp()), "父页未复用源码");
            // 队首还在等待时让同一 Ref 采纳新版。前后两个待执行请求必须使用各自提交时的依赖。
            var updated = ref.call("a", num);
            kernel.executor().tick();
            check(number(results(paused).getFirst()) == 4, "挂起帧没有继续使用旧闭包");
            check(number(results(queued).getFirst()) == 7, "排队期间错误切换了提交时绑定的旧版本");
            check(number(results(updated).getFirst()) == 13, "新版未保留旧字段或未切换代码");
            check(!db.release(LuaCodeLibrary.KEY), "仍在使用的库被释放");
        }
        check(lib.releasePage(page) && !lib.releasePage(page) && lib.getPage("root.lua").isEmpty(), "代码页未归还");
        Files.writeString(path.resolve("cycle.lua"), "import cycle.lua as self\n");
        try { lib.load("cycle.lua"); throw new AssertionError("未拦截循环"); }
        catch (IllegalArgumentException expected) { check(lib.getPage("cycle.lua").isEmpty(), "循环留下残页"); }
    }

    private static void edges(Path dir, LuaKernelImpl kernel, DatabaseRegistryImpl db, LuaCodeLibrary lib) throws Exception {
        Files.writeString(dir.resolve("leaf.lua"), "function pause() flow.sleep(2) return 1 end");
        Path source = dir.resolve("edge.lua");
        Files.writeString(source, """
                import leaf.lua as child
                local shared = { n = 0 }
                local retained
                function leak() retained = child end
                function fail() shared.n = 99 error("rollback") end
                function count() return shared.n end
                function forever() budget.started() while true do end end
                function sum()
                    local n = 0
                    for i=1,50000 do n = n+i end
                    return n
                end
                """);
        var executor = kernel.executor();
        var started = new CountDownLatch(1);
        kernel.functions().register("budget", "started", Side.COMMON, LuaCallable.RunThread.LUA, (context, arguments) -> {
            started.countDown();
            return CompletableFuture.completedFuture(List.of());
        });
        try (var ref = lib.instantiate("edge.lua")) {
            check(number(results(ref.call("sum")).getFirst()) == 1250025000L, "跨时间片重复执行或遗失局部变量");
            try { results(ref.call("fail")); throw new AssertionError("共享操作异常被吞掉"); }
            catch (ExecutionException expected) { check(number(results(ref.call("count")).getFirst()) == 0, "共享数据未回滚"); }
            try { results(ref.call("leak")); throw new AssertionError("共享 local 保留了帧私有代理"); }
            catch (ExecutionException expected) { check(expected.getMessage().contains("local"), "代理泄漏诊断"); }
            var endless = ref.call("forever");
            check(started.await(5, TimeUnit.SECONDS), "脚本未进入执行阶段");
            check(executor.cancel(endless), "取消长脚本");
            try { results(endless); throw new AssertionError("取消后仍完成"); }
            catch (ExecutionException | CancellationException expected) {
                check(executor.state(endless) == LuaExecutor.State.CANCELLED && lib.pendingCalls().isEmpty(), "取消未清理");
            }
            LuaRef.ValueNode child = ref.rootValue().children().get("child");
            var call = ref.call(child, "pause");
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (executor.state(call) != LuaExecutor.State.SUSPENDED) {
                if (System.nanoTime() > deadline) throw new AssertionError("等待叶子节点挂起超时");
                Thread.sleep(1);
            }
            Files.writeString(source, "function updated() return 4 end");
            db.get(FileWeb.KEY, FileWeb.class).orElseThrow().getNode("edge.lua").orElseThrow().retryReload();
            check(ref.checkUpdate() == LuaCodeLibrary.UpdateResult.FAILED, "挂起调用的目标分支被提前清理");
            var saved = LuaSaveCodec.decode(LuaSaveCodec.encode(lib.snapshot(), CODEC), CODEC);
            check(saved.pendingCalls().size() == 1, "重载后挂起的原调用丢失");
            executor.tick();
            executor.tick();
            check(number(results(call).getFirst()) == 1, "旧调用未继续执行");
            check(number(results(ref.call("updated")).getFirst()) == 4, "调用结束后未继续迁移");
        } finally { kernel.functions().unregister("budget", "started"); }
    }

    private static List<DataValue> results(LuaRef.Frame frame) throws Exception {
        return frame.results().toCompletableFuture().get(10, TimeUnit.SECONDS);
    }
    private static long number(DataValue value) { return CODEC.registry().toJava(value, Long.class); }
    private static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
}

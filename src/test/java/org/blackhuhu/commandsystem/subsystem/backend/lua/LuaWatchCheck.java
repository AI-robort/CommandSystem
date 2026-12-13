package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.Command;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.api.sub_system.lua.LuaModule;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaFrame;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.backend.command.BackendRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.invoke.MethodHandles;
import java.util.Optional;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** 从已注册的后端运行实际脚本，控制交付次序以验证每个闭包和各自的退订函数。 */
public final class LuaWatchCheck {
    private static final DataObject EMPTY = DataObjectTypeRegister.builtins().create().builder().build();

    private record Request(String field, DirtyMarkTransfer mark, CompletableFuture<DataObject> result) {
        void complete(int value) { result.complete(EMPTY.with("value", value)); }
    }

    private static final class Data implements Module {
        final BlockingQueue<Request> reads = new LinkedBlockingQueue<>();
        final BlockingQueue<String> events = new LinkedBlockingQueue<>();
        final AtomicInteger writes = new AtomicInteger();

        @Command(template = "get <field:string>", side = Side.SERVER)
        CompletionStage<DataObject> getField(DataObject args, DirtyMarkTransfer dirty) {
            var request = new Request(args.getString("field"), dirty, new CompletableFuture<>());
            reads.add(request);
            return request.result;
        }

        @Command(template = "record <value:string>", side = Side.SERVER)
        DataObject report(DataObject args) {
            writes.incrementAndGet();
            events.add(args.getString("value"));
            return EMPTY;
        }

        Request next(String key) throws Exception {
            var request = reads.poll(5, TimeUnit.SECONDS);
            check(request != null && request.field.equals(key), "意外的读取 " + request + " 期望 " + key);
            return request;
        }

        void expect(String value) throws Exception {
            var got = events.poll(5, TimeUnit.SECONDS);
            check(value.equals(got), "回调结果 " + got + " 期望 " + value);
        }

        @Override public void init(DataObject data) {}
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
        @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) { return Optional.empty(); }
        @Override public boolean release(String key) { return false; }
        @Override public void saveOnRelease() {}
    }

    public static void main(String[] args) throws Exception {
        var backend = new BackendRegistryImpl(Side.SERVER, DataObjectTypeRegister.builtins().create(),
                () -> Side.SERVER, () -> { throw new AssertionError("未请求数据库"); });
        var handle = new ModuleHandle<>(Data.class);
        backend.registerBackendMethod("data", handle);
        backend.registerBackendMethod(LuaModule.KEY, new ModuleHandle<>(LuaModuleImpl.class));
        for (var method : Data.class.getDeclaredMethods()) {
            if (method.isAnnotationPresent(Command.class)) backend.registerCommand(
                    method.getAnnotation(Command.class).template(), "data", MethodHandles.lookup().unreflect(method));
        }
        backend.init(EMPTY);
        var data = handle.get();
        try (var session = LuaSession.open(backend, null, null)) {
            var first = session.run("return command.exec('get single').data.value");
            var single = data.next("single");
            check(single.mark == null, "单次指令不应登记监听");
            single.complete(7);
            done(first);
            check(first.result().toJava().equals(7L), "异步结果没有恢复到原帧");

            done(session.run("""
                    function listen(k)
                        return command.exec("get "..k, function(reply)
                            local v = reply.code == "SUCCESS" and reply.data.value or reply.code
                            command.exec("record "..k..v)
                        end)
                    end
                    stopA = listen("a")
                    stopB = listen("b")
                    """));
            Request a = data.next("a"), b = data.next("b");
            check(a.mark != null && b.mark != null && a.mark != b.mark, "回调不能共享标记");
            a.mark.markDirty();
            a.mark.markDirty();
            b.complete(20);
            data.expect("b20");
            a.complete(10);
            data.expect("a10");
            var updated = data.next("a");
            updated.complete(11);
            data.expect("a11");
            b.mark.markDirty();
            var late = data.next("b");
            done(session.run("stopB() stopB()"));
            late.complete(21);
            b.mark.markDirty();

            a.mark.markDirty();
            data.next("a").result.completeExceptionally(new IllegalStateException("预期的异步失败"));
            data.expect("aEXECUTION_FAILED");
            a.mark.markDirty();
            data.next("a").complete(12);
            data.expect("a12");
            done(session.run("""
                    command.exec('record write', function(reply) command.exec('record '..reply.code) end)
                    """));
            data.expect("write");
            data.expect("SUCCESS");
            done(session.run("stopA() stopB()"));
            check(data.writes.get() == 7, "写指令重复或漏发");

            done(session.run("""
                    command.exec('missing', function(reply) command.exec('record '..reply.code) end)
                    stopD = command.exec('get d', function(reply)
                        command.exec('record d'..reply.data.value)
                        if reply.data.value == 40 then error('expected callback fault') end
                    end)
                    """));
            data.expect("UNKNOWN_COMMAND");
            var d = data.next("d");
            d.complete(40);
            data.expect("d40");
            d.mark.markDirty();
            data.next("d").complete(41);
            data.expect("d41");
            done(session.run("stopD()"));

            done(session.run("stopC = listen('c')"));
            var old = data.next("c");
            old.complete(30);
            data.expect("c30");
            backend.unregisterCommand("get <field:string>");
            old.mark.markDirty();
            done(session.run("command.exec('record final')"));
            data.expect("final");
            check(data.reads.isEmpty() && data.events.isEmpty(), "迟到结果或旧监听泄漏");
        } finally {
            backend.saveOnRelease();
        }
        LuaHostWatchCheck.run();
        LuaFlowCheck.run();
        LuaSchedulerCheck.run();
        LuaSharedSliceCheck.run();
        LuaSharedPageCheck.run();
        org.blackhuhu.commandsystem.api.LuaFileCheck.main(args);
        LuaFileRuntimeCheck.run();
        System.out.println("LuaWatchCheck OK");
    }

    private static void done(LuaFrame frame) throws InterruptedException {
        if (!frame.await(5, TimeUnit.SECONDS) || frame.state() != LuaFrame.State.DONE) {
            throw new AssertionError("Lua 帧未完成 " + frame.state(), frame.error());
        }
    }

    private static void check(boolean pass, String message) {
        if (!pass) throw new AssertionError(message);
    }
}

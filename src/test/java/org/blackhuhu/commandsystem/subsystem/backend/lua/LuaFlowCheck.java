package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaEvent;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaFrame;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.backend.command.BackendRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaFrame.State.*;

/** 使用正式宿主注册表。测试线程仅投递事件和心跳，脚本通过 flow 自己挂起和恢复。 */
final class LuaFlowCheck {
    private LuaFlowCheck() {}

    static void run() throws Exception {
        var codec = DataObjectTypeRegister.builtins().create();
        var empty = codec.builder().build();
        for (var side : List.of(Side.CLIENT, Side.SERVER)) {
            var backend = new BackendRegistryImpl(side, codec, () -> side,
                    () -> { throw new AssertionError("等待不访问账号"); });
            backend.init(empty);
            try (var module = new LuaModuleImpl()) {
                try (var bare = new LuaModuleImpl(List.of(), null)) {
                    bare.init(empty);
                    bare.bind(side, backend);
                    check(bare.kernel().globals().rawget("flow").isNil(), "未注册时核心仍包含 flow");
                }

                module.init(empty);
                module.bind(side, backend);
                var functions = module.functions();
                check(functions.byPrefix("flow").size() == 2 && functions.snapshot().keySet().containsAll(
                        List.of("command.exec", "flow.sleep", "flow.await")), "下属宿主未完整装配");
                try (var a = new LuaSession(module, null, null); var b = new LuaSession(module, null, null)) {
                    sleep(module.executor(), a, b);
                    events(module.executor(), a, b);
                    invalid(a);
                }
            } finally {
                backend.saveOnRelease();
            }
        }
        System.out.println("LuaFlowCheck OK");
    }

    private static void sleep(LuaExecutorImpl executor, LuaSession a, LuaSession b) throws Exception {
        var pulse = executor.currentPulse();
        long start = System.nanoTime();
        done(a.run("flow.sleep(0) flow.sleep(0, 'ticks') flow.sleep(35) return 'ms'"), "ms");
        check(System.nanoTime() - start >= TimeUnit.MILLISECONDS.toNanos(35) && executor.currentPulse() == pulse,
                "毫秒计时提前结束或依赖游戏心跳");
        var timed = a.run("flow.sleep(2, 'ticks') value = 'ticks' return value");
        suspended(timed);
        var queued = a.run("return value");
        var first = new Object();
        executor.beat(first);
        executor.beat(first);
        done(b.run("flow.sleep(20) return 'peer'"), "peer");
        check(timed.state() == SUSPENDED && queued.state() == QUEUED, "同一心跳重复计时或越过队首");
        executor.beat(new Object());
        done(timed, "ticks");
        done(queued, "ticks");
        for (String script : List.of("flow.sleep(60000)", "flow.sleep(50, 'ticks')", "flow.await('late')")) {
            var cancelled = a.run(script + " poison = true");
            suspended(cancelled);
            cancelled.kill();
            check(cancelled.await(3, TimeUnit.SECONDS) && cancelled.state() == CANCELLED, "未取消等待");
        }
        executor.onEvent(LuaEvent.of("late", 1));
        done(a.run("assert(not poison) return 'safe'"), "safe");
    }

    private static void events(LuaExecutorImpl executor, LuaSession a, LuaSession b) throws Exception {
        executor.onEvent(new LuaEvent("changed", Map.of("n", -1), 1));
        var first = a.run("local reply=flow.await('other','changed','changed') return reply.n");
        var second = b.run("return flow.await('changed').n");
        suspended(first);
        suspended(second);
        var hit = new LuaEvent("changed", Map.of("n", 27L), 2);
        executor.onEvent(hit);
        executor.onEvent(new LuaEvent("other", Map.of("n", -1), 3));
        done(first, 27L);
        done(second, 27L);
        check(hit.equals(first.wakeEvent()) && hit.equals(second.wakeEvent()), "命中事件被第二个键覆盖");

        var next = a.run("return flow.await('new').label");
        suspended(next);
        executor.onEvent(LuaEvent.of("other", 4));
        check(next.state() == SUSPENDED, "旧事件唤醒新帧");
        executor.onEvent(new LuaEvent("new", DataObjectTypeRegister.builtins().create().builder()
                .put("label", "收到").build(), 5));
        done(next, "收到");
        var none = b.run("return flow.await('empty') == nil");
        suspended(none);
        executor.onEvent(LuaEvent.of("empty", 6));
        done(none, true);
    }

    private static void invalid(LuaSession session) throws InterruptedException {
        done(session.run("""
                assert(not pcall(flow.await))
                assert(not pcall(flow.await, 'a', 10))
                assert(not pcall(flow.await, '  '))
                assert(not pcall(flow.sleep))
                assert(not pcall(flow.sleep, -1))
                assert(not pcall(flow.sleep, '5'))
                assert(not pcall(flow.sleep, 1.2))
                assert(not pcall(flow.sleep, math.huge))
                assert(not pcall(flow.sleep, 2, 'seconds'))
                assert(not pcall(flow.sleep, 2, 'ticks', 'extra'))
                flow.sleep(0)
                return 'ok'
                """), "ok");
    }

    private static void suspended(LuaFrame frame) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (!frame.isDone() && frame.state() != SUSPENDED && System.nanoTime() < deadline) Thread.sleep(1);
        if (frame.state() != SUSPENDED) throw new AssertionError("没有登记等待 " + frame.state(), frame.error());
    }

    private static void done(LuaFrame frame, Object expected) throws InterruptedException {
        if (!frame.await(3, TimeUnit.SECONDS) || frame.state() != DONE) {
            throw new AssertionError("flow 调用失败 " + frame.state(), frame.error());
        }
        check(expected.equals(frame.result().toJava()), "flow 返回数据错误 " + frame.result());
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}

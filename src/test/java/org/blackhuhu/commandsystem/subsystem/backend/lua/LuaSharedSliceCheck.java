package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.squiddev.cobalt.LuaError;
import org.squiddev.cobalt.LuaTable;
import org.squiddev.cobalt.function.LibFunction;
import org.squiddev.cobalt.function.LuaFunction;

import java.util.ArrayList;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.squiddev.cobalt.Constants.NONE;

/** 直接驱动同一协程的工作片和共享片，精确检查中断位置、移交边界和回滚结果。 */
final class LuaSharedSliceCheck {
    private final LuaKernelImpl kernel = new LuaKernelImpl();
    private final LuaTable environment = kernel.environment();

    static void run() throws Exception {
        var test = new LuaSharedSliceCheck();
        LuaThreadAccess.requireIsolation(test.kernel.state());
        test.clock();
        test.transitions();
        test.budget();
        check(LuaSlice.active(test.kernel.state()) == null, "片段结束后残留线程绑定");
    }

    private LuaSlice script(String source) {
        var closure = kernel.createClosure(kernel.compile(source, "@slice-check"), environment);
        return new LuaSlice(kernel.state(), closure);
    }

    private void clock() throws LuaError {
        var call = script("tick(); tick(); return 7");
        Runnable firstAlarm = call.interruptForResume();
        var count = new AtomicInteger();
        environment.rawset("tick", LibFunction.createV((vm, args) -> {
            check(LuaSlice.active(vm) == call, "时钟目标与当前帧不一致");
            count.incrementAndGet();
            firstAlarm.run();
            return NONE;
        }));
        check(call.resume(NONE) == null && count.get() == 1, "活动片段未响应自己的时钟");
        check(call.resume(NONE).first().checkInteger() == 7 && count.get() == 2 && call.finished(),
                "上一片的迟到时钟中断了恢复中的帧");
    }

    private void transitions() throws LuaError {
        environment.rawset("blocked", LibFunction.createV((vm, args) -> {
            LuaSlice.checkHostAllowed(vm);
            return NONE;
        }));
        var result = script("""
                local total = 0
                local function add() total = total + 1 end
                local t = {}
                local alias = { n = 1 }
                t.self = t
                t.child = alias
                return function() total = total + 1; return 17 end,
                       function() add(); return 18 end,
                       function() t.child = { n = 7 }; alias = t.child end,
                       function() alias.n = 22; t.self = {}; t.child = nil; t.extra = 1; error("abort") end,
                       function() for i = 1, 100000 do alias.n = i end end,
                       function() alias.n = 33; total = 33 end,
                       function()
                           assert(t.self == t and alias == t.child and t.extra == nil)
                           return total, t.child.n
                       end,
                       function() alias.n = 99; pcall(blocked) end
                """).resume(NONE);
        var entries = new ArrayList<LuaFunction>();
        for (int i = 1; i <= result.count(); i++) entries.add(result.arg(i).checkFunction());
        var access = StaticAccess.analyze(kernel.state(), environment, entries);
        for (int index = 0; index < 2; index++) {
            var add = handoff(entries.get(index), access);
            check(add.resumeSerial(NONE, () -> false) == null && !add.transferring() && !add.finished(),
                    "简单加法或辅助函数结束后没有交回工作池");
            check(add.resume(NONE).first().checkInteger() == 17 + index, "回池后的返回结果错误");
        }
        // 下一次备份必须覆盖运行时刚替换的子表，不能继续使用页面发布时的表引用。
        handoff(entries.get(2), access).resumeSerial(NONE, () -> false);
        for (int index = 3; index <= 4; index++) {
            var bad = handoff(entries.get(index), access);
            try {
                bad.resumeSerial(NONE, () -> false);
                throw new AssertionError("共享段异常或超限后仍然成功");
            } catch (LuaError expected) {
                check(index != 3 || expected.getMessage().contains("abort"), "未执行到预期错误");
            }
        }
        var cancelled = handoff(entries.get(5), access);
        var checks = new AtomicInteger();
        try {
            cancelled.resumeSerial(NONE, () -> checks.incrementAndGet() > 1);
            throw new AssertionError("共享段提交前没有复核取消");
        } catch (CancellationException expected) {
            check(cancelled.finished(), "取消没有发生在修改完成后的提交点");
        }
        var trapped = handoff(entries.get(7), access);
        try {
            trapped.resumeSerial(NONE, () -> false);
            throw new AssertionError("pcall 吞掉的宿主调用错误未触发回滚");
        } catch (LuaError expected) {
            check(trapped.finished(), "脚本未正常捕获宿主拒绝");
        }
        var read = handoff(entries.get(6), access).resumeSerial(NONE, () -> false);
        check(read.first().checkInteger() == 2 && read.arg(2).checkInteger() == 7, "共享值或环形表未原位恢复");
    }

    private LuaSlice handoff(LuaFunction entry, StaticAccess access) throws LuaError {
        var call = new LuaSlice(kernel.state(), entry, access);
        check(call.resume(NONE) == null && call.transferring() && !call.finished(), "共享访问没有在操作前移交");
        return call;
    }

    private void budget() throws LuaError {
        var loop = script("local n = 0; for i = 1, 10000000 do n = n + 1 end; return n");
        int slices = 0;
        try {
            while (slices < 1100 && !loop.finished()) {
                loop.resume(NONE);
                slices++;
            }
            throw new AssertionError("分片续跑绕过了累计执行限额");
        } catch (IllegalStateException expected) {
            check(slices > 1 && expected.getMessage().contains("累计执行限额"), "工作片未正常轮转或预算错误");
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}

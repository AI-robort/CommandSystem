package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.blackhuhu.commandsystem.api.sub_system.lua.LuaModule;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaExecutor;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaFrame;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaFunctionContainer;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.RunSide;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_value.LuaValues;
import org.squiddev.cobalt.*;
import org.squiddev.cobalt.debug.DebugFrame;
import org.squiddev.cobalt.function.ResumableVarArgFunction;

/** 下属宿主在当前帧登记等待。挂起和唤醒之间，函数容器不保存任何帧或 Lua 参数。 */
public final class LuaWaitFunction extends ResumableVarArgFunction<Void> implements LuaFunctionContainer {
    @FunctionalInterface
    public interface Request {
        void register(LuaExecutor executor, LuaFrame frame, Varargs arguments) throws LuaError;
    }

    private final LuaExecutor executor;
    private final String name;
    private final Request request;

    public LuaWaitFunction(LuaModule module, String name, Request request) {
        this.executor = module.executor();
        this.name = name;
        this.request = request;
    }

    @Override public String name() { return name; }
    @Override public RunSide runSide() { return RunSide.BOTH; }
    @Override public LuaValue luaFunction() { return this; }

    @Override protected Varargs invoke(LuaState vm, DebugFrame context, Varargs args)
            throws LuaError, UnwindThrowable {
        var frame = executor.currentFrame();
        if (frame == null || frame.state() != LuaFrame.State.RUNNING || frame.atomicDepth() != 0) {
            throw LuaValues.utf8Error(name + " 需要可挂起的执行帧");
        }
        try {
            request.register(executor, frame, args);
        } catch (IllegalArgumentException | IllegalStateException | ArithmeticException error) {
            throw LuaValues.utf8Error(name + " 等待失败 " + error.getMessage());
        }
        return LuaThread.yield(vm, Constants.NONE);
    }

    @Override public Varargs resume(LuaState vm, Void ignored, Varargs args) throws LuaError {
        var event = executor.currentFrame().wakeEvent();
        if (event == null) throw LuaValues.utf8Error(name + " 缺少唤醒事件");
        try {
            return HostValues.toLua(event.snapshot());
        } catch (IllegalArgumentException error) {
            throw LuaValues.utf8Error("事件数据转换失败 " + error.getMessage());
        }
    }
}

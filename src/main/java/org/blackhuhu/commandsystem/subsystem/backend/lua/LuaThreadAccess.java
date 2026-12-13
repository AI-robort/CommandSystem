package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.squiddev.cobalt.LuaState;
import org.squiddev.cobalt.LuaThread;

/** Cobalt 0.9.9 的三个目标都必须在游戏层完成织入，才可启动共享状态的工作线程。 */
public interface LuaThreadAccess {
    void commandsystem$setCurrent(LuaThread current);

    interface ThreadTarget {}
    interface InterpreterTarget {}

    static void requireIsolation(LuaState state) {
        if (!LuaThreadAccess.class.isInstance(state) || !ThreadTarget.class.isAssignableFrom(LuaThread.class)) {
            throw new IllegalStateException("Cobalt 缺少 LuaState 或 LuaThread 的帧隔离 Mixin");
        }
        try {
            // 解释器为包内类。只加载和校验，不提前执行静态初始化。
            var interpreter = Class.forName("org.squiddev.cobalt.function.LuaInterpreter", false,
                    LuaState.class.getClassLoader());
            if (!InterpreterTarget.class.isAssignableFrom(interpreter)) {
                throw new IllegalStateException("Cobalt 缺少 LuaInterpreter 的共享访问 Mixin");
            }
        } catch (ClassNotFoundException failure) {
            throw new IllegalStateException("无法加载 Cobalt 0.9.9 解释器", failure);
        }
    }
}

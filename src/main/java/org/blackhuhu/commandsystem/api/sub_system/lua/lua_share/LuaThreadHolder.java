package org.blackhuhu.commandsystem.api.sub_system.lua.lua_share;

/**
 * LuaThreadHolder —— 已合并进执行器。
 *
 * <p>旧入口只表示 Lua 串行线程。帧可在并行池和串行线程间移交，不能按固定线程判断归属。
 *
 * @deprecated 能力已并入
 *             {@link org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaExecutor#luaThread()}。
 *             保留此接口以兼容旧版调用。
 */
@Deprecated
public interface LuaThreadHolder {

    /**
     * 本端专用的 Lua 串行线程。
     *
     * @return 本端 Lua 线程
     * @deprecated 改用
     *             {@link org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaExecutor#luaThread()}。
     */
    @Deprecated
    Thread luaThread();
}

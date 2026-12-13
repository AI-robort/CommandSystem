package org.blackhuhu.commandsystem.api.sub_system.lua.lua_share;

/**
 * LuaHeartbeat —— 已合并进执行器。
 *
 * <p>逻辑端共用一份心跳，由执行器按游戏刻推进，不随线程或账号数量增加。
 *
 * @deprecated 能力已并入
 *             {@link org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaExecutor#currentPulse()}
 *             与
 *             {@link org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaExecutor#beat(Object)}。
 *             保留此接口以兼容旧版调用。
 */
@Deprecated
public interface LuaHeartbeat {

    /**
     * 读当前心跳对象（Lua 线程调用）。
     *
     * @return 当前心跳对象；尚未投入过返回 null
     * @deprecated 改用
     *             {@link org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaExecutor#currentPulse()}。
     */
    @Deprecated
    Object current();

    /**
     * 投心跳对象（Minecraft 主线程每 tick 调用）。
     *
     * @param pulse 本 tick 新建的心跳对象
     * @deprecated 改用
     *             {@link org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaExecutor#beat(Object)}。
     */
    @Deprecated
    void beat(Object pulse);
}

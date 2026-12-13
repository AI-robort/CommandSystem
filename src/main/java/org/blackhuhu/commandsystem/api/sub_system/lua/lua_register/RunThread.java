package org.blackhuhu.commandsystem.api.sub_system.lua.lua_register;

/**
 * RunThread —— Lua API 函数的<b>执行线程</b>（见 LuaCallable.runThread）：
 * {@link #MINECRAFT} 投 Minecraft 服务器主线程执行（世界操作必须；调用协程挂起等结果，
 * 脚本侧写法无差别）；{@link #LUA} 在 lua 工作线程就地执行（默认，纯计算/查询类用）。
 */
public enum RunThread {
    MINECRAFT,
    LUA
}

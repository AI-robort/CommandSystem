package org.blackhuhu.commandsystem.api.data;

/**
 * Lua 数据快照。仅保存可隔离的普通数据，不持有 LuaState、线程或调用帧。
 * 与 Cobalt 的 LuaValue 同名，两者同时使用时用完整类名区分。
 */
public non-sealed interface LuaValue extends Value {
    /** 在所属 Ref 的安全范围内读取。返回值与缓存隔离，修改返回的 Lua 表不改变缓存。 */
    org.squiddev.cobalt.LuaValue value();
}

package org.blackhuhu.commandsystem.api.subsystem.lua;

import org.jetbrains.annotations.ApiStatus;
import org.squiddev.cobalt.LuaThread;

/** 由 LuaStateMixin 实现，供 LuaThread 的字段重定向使用。 */
@ApiStatus.Internal
public interface LuaThreadAccess {
    void commandsystem$setCurrent(LuaThread current);
}

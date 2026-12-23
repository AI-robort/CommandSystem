package org.blackhuhu.commandsystem.api.subsystem.lua;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.luaRef;

import java.util.UUID;

/** 玩家可见的调用记录，只包含调用编号和所属实例。 */
public interface LuaFrame {

    UUID getCallId();

    luaRef getRef();
}

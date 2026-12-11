package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.squiddev.cobalt.LuaThread;

public interface LuaThreadAccess {
    void commandsystem$setCurrent(LuaThread current);
}

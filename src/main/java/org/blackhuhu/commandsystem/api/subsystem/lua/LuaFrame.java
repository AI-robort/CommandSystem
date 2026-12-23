package org.blackhuhu.commandsystem.api.subsystem.lua;

import org.blackhuhu.commandsystem.api.backend.CommandFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.luaRef;

import java.util.Optional;
import java.util.UUID;

public interface LuaFrame {

    UUID getCallId();

    luaRef getRef();

    Optional<CommandFrame> getCommandFrame();
}
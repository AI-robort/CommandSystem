package org.blackhuhu.commandsystem.util.data_object.value;

import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.util.data_object.ValueNode;
import org.blackhuhu.commandsystem.util.data_object.snapshot.LuaSnapshot;

import java.util.Objects;

/** Lua 表只交付隔离副本，不持有 Lua 核心或帧。 */
public final class LuaValue extends ValueNode implements org.blackhuhu.commandsystem.api.data.LuaValue {
    private volatile LuaSnapshot lua;
    private final Object parsed;

    public LuaValue(ValueNode source, DataType type, LuaSnapshot lua, Object parsed) {
        super(source, Objects.requireNonNull(type));
        this.lua = Objects.requireNonNull(lua);
        this.parsed = parsed;
    }

    @Override public org.squiddev.cobalt.LuaValue value() { return lua.copy(); }

    @Override protected void refreshContainer(ValueNode next) { lua = ((LuaValue) next).lua; }

    @Override protected Object original() { return parsed == null ? lua : parsed; }
}

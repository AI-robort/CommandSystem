package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.blackhuhu.commandsystem.api.sub_system.lua.lua_value.LuaValues;
import org.squiddev.cobalt.Constants;
import org.squiddev.cobalt.LuaError;
import org.squiddev.cobalt.ValueFactory;
import org.squiddev.cobalt.Varargs;

import java.util.concurrent.CompletionException;

/** 只有在 Lua 执行片段中才将宿主回执转成 VM 值。 */
record LuaReply(Object value, Throwable failure) {
    Varargs values(boolean callback) throws LuaError {
        Throwable cause = failure;
        if (cause == null) {
            try { return HostValues.toLua(value); }
            catch (IllegalArgumentException invalid) { cause = invalid; }
        }
        while (cause instanceof CompletionException && cause.getCause() != null) cause = cause.getCause();
        String message = cause.getMessage() == null ? "宿主调用失败" : cause.getMessage();
        if (!callback) throw LuaValues.utf8Error(message);
        return ValueFactory.varargsOf(Constants.NIL, LuaValues.toValue(message));
    }
}

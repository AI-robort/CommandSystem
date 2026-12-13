package org.blackhuhu.commandsystem.mixin.lua;

import org.blackhuhu.commandsystem.subsystem.backend.lua.LuaSlice;
import org.blackhuhu.commandsystem.subsystem.backend.lua.LuaThreadAccess;
import org.squiddev.cobalt.*;
import org.squiddev.cobalt.debug.Upvalue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

/** 解释器已经保存当前 pc。中断发生在实际访问之前，恢复时重新执行当前指令。 */
@Mixin(targets = "org.squiddev.cobalt.function.LuaInterpreter", remap = false)
abstract class AccessMixin implements LuaThreadAccess.InterpreterTarget {
    @Redirect(method = "execute", require = 3, allow = 3, at = @At(value = "INVOKE",
        target = "Lorg/squiddev/cobalt/debug/Upvalue;getValue()Lorg/squiddev/cobalt/LuaValue;"))
    private static LuaValue commandsystem$read(Upvalue cell) throws LuaError, UnwindThrowable {
        LuaSlice.beforeAccess(cell);
        return cell.getValue();
    }

    @Redirect(method = "execute", require = 1, allow = 1, at = @At(value = "INVOKE",
        target = "Lorg/squiddev/cobalt/debug/Upvalue;setValue(Lorg/squiddev/cobalt/LuaValue;)V"))
    private static void commandsystem$write(Upvalue cell, LuaValue value) throws LuaError, UnwindThrowable {
        LuaSlice.beforeAccess(cell);
        cell.setValue(value);
    }
}

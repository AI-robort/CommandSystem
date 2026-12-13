package org.blackhuhu.commandsystem.mixin.lua;

import org.blackhuhu.commandsystem.subsystem.backend.lua.LuaThreadAccess;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.squiddev.cobalt.*;

@Mixin(value = LuaThread.class, remap = false)
abstract class LuaThreadMixin implements LuaThreadAccess.ThreadTarget {
    @Redirect(method = {"yield", "resume", "loop"}, require = 3, allow = 3,
        at = @At(value = "FIELD", opcode = Opcodes.GETFIELD,
            target = "Lorg/squiddev/cobalt/LuaState;currentThread:Lorg/squiddev/cobalt/LuaThread;"))
    private static LuaThread commandsystem$readCurrent(LuaState state) {
        return state.getCurrentThread();
    }

    @Redirect(method = "loop", require = 1, allow = 1,
        at = @At(value = "FIELD", opcode = Opcodes.PUTFIELD,
            target = "Lorg/squiddev/cobalt/LuaState;currentThread:Lorg/squiddev/cobalt/LuaThread;"))
    private static void commandsystem$writeCurrent(LuaState state, LuaThread current) {
        ((LuaThreadAccess) (Object) state).commandsystem$setCurrent(current);
    }
}

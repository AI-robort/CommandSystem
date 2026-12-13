package org.blackhuhu.commandsystem.mixin.lua;

import org.blackhuhu.commandsystem.subsystem.backend.lua.LuaSlice;
import org.blackhuhu.commandsystem.subsystem.backend.lua.LuaThreadAccess;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.squiddev.cobalt.*;

@Mixin(value = LuaState.class, remap = false)
abstract class LuaStateMixin implements LuaThreadAccess {
    @Shadow LuaThread currentThread;
    @Shadow private volatile boolean interrupted;

    @Redirect(method = {"getCurrentThread", "handleInterrupt"}, require = 4, allow = 4,
        at = @At(value = "FIELD", opcode = Opcodes.GETFIELD,
            target = "Lorg/squiddev/cobalt/LuaState;currentThread:Lorg/squiddev/cobalt/LuaThread;"))
    private LuaThread commandsystem$readCurrent(LuaState state) {
        LuaSlice frame = LuaSlice.active(state);
        return frame == null ? currentThread : frame.current;
    }

    @Override public void commandsystem$setCurrent(LuaThread thread) {
        LuaSlice frame = LuaSlice.active((LuaState) (Object) this);
        if (frame == null) currentThread = thread;
        else frame.current = thread;
    }

    @Redirect(method = "isInterrupted", require = 1, allow = 1,
        at = @At(value = "FIELD", opcode = Opcodes.GETFIELD, target = "Lorg/squiddev/cobalt/LuaState;interrupted:Z"))
    private boolean commandsystem$readInterrupt(LuaState state) {
        LuaSlice frame = LuaSlice.active(state);
        return frame == null ? interrupted : frame.pollInterrupt();
    }

    @Redirect(method = {"interrupt", "handleInterrupt", "handleInterruptWithoutYield"}, require = 4, allow = 4,
        at = @At(value = "FIELD", opcode = Opcodes.PUTFIELD, target = "Lorg/squiddev/cobalt/LuaState;interrupted:Z"))
    private void commandsystem$writeInterrupt(LuaState state, boolean flag) {
        LuaSlice frame = LuaSlice.active(state);
        if (frame == null) interrupted = flag;
        else frame.interrupted = flag;
    }
}

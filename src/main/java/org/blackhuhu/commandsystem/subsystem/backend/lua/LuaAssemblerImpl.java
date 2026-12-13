package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.blackhuhu.commandsystem.api.sub_system.lua.LuaModule;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_assembly.LuaAssembler;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaFunctionContainer;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.RunSide;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_runtime.LuaRuntime;

import java.util.Map;

/** 宿主容器负责线程切换。装配只接受本端注册表选出的入口。 */
record LuaAssemblerImpl(RunSide side) implements LuaAssembler {
    @Override public int assemble(LuaModule module) {
        return install(module, module.functions().snapshot());
    }

    @Override public LuaFunctionContainer adapt(LuaFunctionContainer source) {
        return source.runSide() == side || source.runSide() == RunSide.BOTH ? source : null;
    }

    @Override public int assemble(LuaRuntime runtime, Map<String, LuaFunctionContainer> functions) {
        var selected = runtime.module().functions().snapshot();
        for (var entry : functions.entrySet()) {
            if (selected.get(entry.getKey()) != entry.getValue()) throw new IllegalArgumentException("未登记的宿主入口");
        }
        return install(runtime.module(), functions);
    }

    private int install(LuaModule module, Map<String, LuaFunctionContainer> functions) {
        if (side != module.side()) throw new IllegalArgumentException("装配端与模块不一致");
        int count = 0;
        for (var entry : functions.entrySet()) {
            var adapted = adapt(entry.getValue());
            if (adapted == null) continue;
            var path = entry.getKey();
            int dot = path.indexOf('.');
            if (dot < 1 || !path.substring(dot + 1).equals(adapted.name())) throw new IllegalArgumentException(path);
            module.kernel().install(path.substring(0, dot), adapted);
            count++;
        }
        return count;
    }
}

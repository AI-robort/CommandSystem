package org.blackhuhu.commandsystem.api.sub_system.lua.lua_host;

import org.blackhuhu.commandsystem.api.sub_system.lua.LuaModule;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaCallable;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaFunctionContainer;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.RunSide;

/**
 * 为客户端运行时创建物品缓存的创建和关闭函数。
 * <p>宿主声明为 {@code @LuaApiHost(prefix = "inventory", clientOnly = true)}。接口保留方法元数据，由具体宿主类负责注册。
 */
public interface InventoryLuaHost {
    @LuaCallable(factory = true, runSide = RunSide.CLIENT)
    LuaFunctionContainer create(LuaModule module);

    @LuaCallable(factory = true, runSide = RunSide.CLIENT)
    LuaFunctionContainer close(LuaModule module);
}

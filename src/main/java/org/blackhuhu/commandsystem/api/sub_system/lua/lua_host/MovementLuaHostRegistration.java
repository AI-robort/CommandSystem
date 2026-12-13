package org.blackhuhu.commandsystem.api.sub_system.lua.lua_host;

import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaCallable;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.RunSide;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.RunThread;

import java.util.List;
import java.util.Map;

/**
 * 客户端移动函数的独立宿主契约。具体实现标注类级版本及
 * {@code @LuaApiHost(key = MovementLuaHostRegistration.KEY, clientOnly = true)}。
 * 注册桥只从胜出宿主收集函数。独立服务端不加载实现，集成服务器不装配这些客户端函数。
 */
public interface MovementLuaHostRegistration {
    /** 下属宿主版本选择键。 */
    String KEY = "commandsystem:movement";

    /** 本宿主提供的脚本前缀。 */
    String PREFIX = "movement";

    @LuaCallable(prefix = PREFIX, runSide = RunSide.CLIENT, runThread = RunThread.MINECRAFT)
    Map<String, Double> position(String dimension, String uuid);

    @LuaCallable(prefix = PREFIX, runSide = RunSide.CLIENT, runThread = RunThread.MINECRAFT)
    List<List<Double>> surfaces(String dimension, String uuid, int tileX, int tileY, int tileZ);

    @LuaCallable(prefix = PREFIX, runSide = RunSide.CLIENT)
    String order();

    @LuaCallable(prefix = PREFIX, runSide = RunSide.CLIENT)
    String goals(Object targets);
}

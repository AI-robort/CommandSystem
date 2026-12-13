package org.blackhuhu.commandsystem.api.sub_system.lua.lua_host;

import org.blackhuhu.commandsystem.api.sub_system.lua.LuaModule;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaCallable;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaFunctionContainer;

/** 双端的协程等待入口。只挂起当前帧，不阻塞工作线程或游戏主线程。 */
public interface FlowLuaHostRegistration {
    String KEY = "commandsystem:flow";
    String PREFIX = "flow";

    /**
     * {@code flow.sleep(n)} 默认等待 n 毫秒，{@code flow.sleep(n, "ticks")} 等待本端 n 个游戏刻。
     * n 必须是非负整数，零表示让出一次执行机会。恢复后返回 nil。
     */
    @LuaCallable(prefix = PREFIX, factory = true)
    LuaFunctionContainer sleep(LuaModule module);

    /**
     * {@code flow.await(key, ...)} 等待一个或多个非空字符串键。首个命中返回事件数据，
     * 同时撤销本次的全部登记。没有超时参数，已投递的历史事件不补发。
     */
    @LuaCallable(prefix = PREFIX, factory = true)
    LuaFunctionContainer await(LuaModule module);
}

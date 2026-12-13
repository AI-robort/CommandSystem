package org.blackhuhu.commandsystem.api.sub_system.lua.lua_host;

import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaRef;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaCallable;

/**
 * 在调用者所属控制包内读取文本并判断文件是否存在。调用者不能指定其他包。
 * <p>宿主声明为 {@code @LuaApiHost(prefix = "pack")}。接口保留方法元数据，由具体宿主类负责注册。
 */
public interface PackApiHost {
    @LuaCallable
    String read(LuaRef caller, String path);

    @LuaCallable
    boolean exists(LuaRef caller, String path);
}

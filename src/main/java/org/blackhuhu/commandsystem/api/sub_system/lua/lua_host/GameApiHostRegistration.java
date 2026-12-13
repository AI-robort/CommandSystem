package org.blackhuhu.commandsystem.api.sub_system.lua.lua_host;

import java.util.List;
import java.util.Map;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaRef;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaCallable;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.RunSide;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.RunThread;

/**
 * 游戏环境、诊断及服务端操作。执行端和线程由各方法的注解指定。
 * <p>宿主声明为 {@code @LuaApiHost(prefix = "game")}。接口保留方法元数据，由具体宿主类负责注册。
 */
public interface GameApiHostRegistration {
    @LuaCallable
    String echo(String message);

    @LuaCallable
    Map<String, Object> mirror(Map<String, Object> data);

    @LuaCallable
    String whoami(LuaRef self);

    @LuaCallable
    long heal(LuaRef self, long amount);

    @LuaCallable(runThread = RunThread.MINECRAFT)
    String syncEcho(String message);

    @LuaCallable(runThread = RunThread.MINECRAFT)
    String failingSync();

    @LuaCallable
    long now();

    @LuaCallable
    long clock();

    @LuaCallable
    String playerName();

    @LuaCallable
    long gameTime();

    @LuaCallable(runThread = RunThread.MINECRAFT, runSide = RunSide.SERVER)
    long spawnUnit(String type, String playerName, double ahead);

    @LuaCallable(runThread = RunThread.MINECRAFT, runSide = RunSide.SERVER)
    List<Map<String, Object>> queryNearby(String playerName, double range);

    @LuaCallable(runThread = RunThread.MINECRAFT, runSide = RunSide.SERVER)
    boolean commandMove(int entityId, double x, double y, double z);
}

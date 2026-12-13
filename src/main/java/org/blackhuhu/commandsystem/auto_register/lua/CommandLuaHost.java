package org.blackhuhu.commandsystem.auto_register.lua;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_host.CommandLuaHostRegistration;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_host.CommandRejectedException;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaRef;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaApiHost;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaFunctionRegistry.Context;
import org.blackhuhu.commandsystem.api.util.version.Version;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;

/** 同一逻辑端共用宿主。每次提交都沿用本次调用的账号和界面来源。 */
@Version("1.0.0")
@LuaApiHost(key = CommandLuaHostRegistration.KEY)
public final class CommandLuaHost implements CommandLuaHostRegistration {
    @Override
    public CompletionStage<DataObject> exec(Context caller, String input) {
        return caller.execute(input);
    }

    @Override
    public CompletionStage<DataObject> exec(Context caller, String input, DirtyMarkTransfer dirty) {
        return caller.execute(input, dirty);
    }

    @Override
    public String template(LuaRef caller, String key, Object data) throws CommandRejectedException {
        if (caller == null) throw new CommandRejectedException("指令模板需要已绑定控制包的 Lua 实例");
        var frame = caller.runtime().executor().currentFrame();
        if (frame == null || frame.ownerRef() != caller) {
            throw new CommandRejectedException("指令模板需要当前控制包的 Lua 调用帧");
        }
        // Lua 的空表也可能转换为空列表。非空表必须按字段名提供参数。
        if (!(data instanceof DataObject) && !(data instanceof List<?> list && list.isEmpty())
                && !(data instanceof Map<?, ?> map && map.keySet().stream().allMatch(String.class::isInstance))) {
            throw new CommandRejectedException("模板 " + key + " 需要具名参数表");
        }
        // 当前控制包尚无按键装载的模板库，不能将不受信任的模板键直接作为指令文本。
        throw new CommandRejectedException("当前控制包未装载指令模板 " + key);
    }
}

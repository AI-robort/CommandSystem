package org.blackhuhu.commandsystem.auto_register.lua;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.lua.LuaApiHost;
import org.blackhuhu.commandsystem.api.backend.lua.LuaCallable;
import org.blackhuhu.commandsystem.api.backend.lua.LuaFunctionRegistry;
import org.blackhuhu.commandsystem.api.backend.lua.LuaKernel;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.auto_register.data_object_type_register.BuiltinCodecs;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;

import java.util.List;
import java.util.concurrent.CompletionStage;

/** 保留旧脚本的 command.exec 和 flow.sleep 入口，身份和等待均由当前帧提供。 */
@Version("1.0.0")
@LuaApiHost(key = "commandsystem:core", prefix = "command")
public final class CoreLuaHost {
    @LuaCallable
    public CompletionStage<DataObject> exec(LuaFunctionRegistry.Context caller, String input) {
        if (input == null || input.isBlank()) throw new IllegalArgumentException("指令不能为空");
        return caller.execute(input);
    }

    @LuaCallable(prefix = "flow", factory = true)
    public LuaFunctionRegistry.Handler sleep(LuaKernel kernel) {
        var integers = new BuiltinCodecs.Integer64();
        return (context, arguments) -> {
            if (arguments.size() != 1 || !DataTypes.LONG.equals(arguments.getFirst().type())) {
                throw new IllegalArgumentException("flow.sleep 需要一个非负整数刻数");
            }
            long ticks = integers.decodeJava(arguments.getFirst().bytes());
            return kernel.executor().delay(ticks).thenApply(ignored -> List.of());
        };
    }
}

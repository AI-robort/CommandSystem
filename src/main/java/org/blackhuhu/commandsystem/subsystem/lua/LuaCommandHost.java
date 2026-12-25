package org.blackhuhu.commandsystem.subsystem.lua;

import org.blackhuhu.commandsystem.api.subsystem.lua.RegisterLuaFunction;
import org.blackhuhu.commandsystem.api.subsystem.lua.RegisterLuaHost;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.backend.command.CommandScope;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** command.exec 接收一条完整指令。指令树决定目标、参数类型、转发方向和权限。 */
@Version("1.0")
@RegisterLuaHost("command")
public final class LuaCommandHost {
    @RegisterLuaFunction
    private CompletionStage<List<ValueContainer>> exec(List<ValueContainer> args) {
        if (args.size() != 1 || !DataTypes.STRING.equals(args.getFirst().current().type()))
            return CompletableFuture.completedStage(LuaValues.errorReply("INVALID_ARGUMENT"));
        var text = args.getFirst().toJava(String.class);
        if (text.isBlank()) return CompletableFuture.completedStage(LuaValues.errorReply("INVALID_ARGUMENT"));
        return CommandScope.exec(text).thenApply(LuaValues::reply);
    }
}

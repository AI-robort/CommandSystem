package org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua;

import org.blackhuhu.commandsystem.api.subsystem.lua.LuaFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;

import java.util.List;
import java.util.concurrent.CompletionStage;

@FunctionalInterface
public interface LuaFunction {

    CompletionStage<List<ValueContainer>> function(
            LuaFrame frame,
            List<ValueContainer> args
    );
}

package org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;

import java.util.List;
import java.util.concurrent.CompletionStage;

/** 供 Lua 调用的 Java 函数。只接收脚本实参，调用帧由所属 Ref 在内部管理。 */
@FunctionalInterface
public interface LuaFunction {
    /** 参数和返回值按位置排列，保留中间及末尾的显式 nil。无返回值时交付空列表。 */
    CompletionStage<List<ValueContainer>> function(List<ValueContainer> args);
}

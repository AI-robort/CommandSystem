package org.blackhuhu.commandsystem.api.sub_system.lua.lua_host;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaRef;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaCallable;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaFunctionRegistry;

import java.util.concurrent.CompletionStage;

/**
 * 脚本通过 command.exec 提交后端指令，包括页面修改。调用者和界面来源由宿主注入。
 * 具体实现标注类级版本及 {@code @LuaApiHost(key = CommandLuaHostRegistration.KEY)}。
 * 注册桥只从胜出宿主收集函数。
 */
public interface CommandLuaHostRegistration {
    /** 下属宿主版本选择键。 */
    String KEY = "commandsystem:command";

    /** 本宿主提供的脚本前缀。 */
    String PREFIX = "command";

    @LuaCallable(prefix = PREFIX)
    String template(LuaRef caller, String key, Object data) throws CommandRejectedException;

    /**
     * 脚本只传 {@code command.exec(input)}。沿用 {@link LuaFunctionRegistry.Context#execute(String)}
     * 的来源与统一回执，等待时挂起本帧，完成后由执行器恢复。
     */
    @LuaCallable(prefix = PREFIX)
    CompletionStage<DataObject> exec(LuaFunctionRegistry.Context caller, String input);

    /**
     * {@code local stop = command.exec(input, function(reply) ... end)}。
     * 经 {@link LuaFunctionRegistry.Context#execute(String, DirtyMarkTransfer)} 读取。
     * 首次及每次刷新各交付一条统一回执。脚本调用 {@code stop()} 可提前退订。
     */
    @LuaCallable(prefix = PREFIX)
    CompletionStage<DataObject> exec(LuaFunctionRegistry.Context caller, String input, DirtyMarkTransfer dirty);
}

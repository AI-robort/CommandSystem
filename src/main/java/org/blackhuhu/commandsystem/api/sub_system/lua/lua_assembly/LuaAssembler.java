package org.blackhuhu.commandsystem.api.sub_system.lua.lua_assembly;

import org.blackhuhu.commandsystem.api.sub_system.lua.LuaModule;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaFunctionContainer;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaFunctionRegistry;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.RunSide;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_runtime.LuaRuntime;

import java.util.Map;

/**
 * 将本端注册表选出的函数装入候选核心。装配与编译、执行互斥。
 * 只按登记路径装载，不按业务前缀补装函数。调用身份到实际执行时才从当前帧取得。
 */
public interface LuaAssembler {

    /** 目标逻辑端，CLIENT 或 SERVER。 */
    RunSide side();

    /**
     * 在模块初始化时读取一次 {@link LuaFunctionRegistry#snapshot()}，按完整路径逐个适配，
     * 通过 {@code module.kernel().install(prefix, function)} 安装可见的函数。
     * 空表合法，不能创建未登记的前缀。适配失败不得发布半装配的核心。
     *
     * @param module 正在装配的本端模块，不需要先创建账号运行时
     * @return 成功装载的函数数量
     * @throws IllegalArgumentException 模块与装配器逻辑端不同，或包含无效路径
     * @throws IllegalStateException 宿主绑定、线程包装或函数安装失败
     */
    int assemble(LuaModule module);

    /**
     * 本端及 BOTH 方法使用本地实现。服务端忽略 CLIENT 方法。
     * 客户端对 SERVER 方法只能使用已授权的转发桩，无适配器时跳过或拒绝。
     * MINECRAFT 方法先取得 Java 快照，挂起后投递到对应游戏主线程。
     * 不支持线程切换时拒绝装配，不能在 Lua 线程直接调用。
     *
     * @return 已适配的容器，不适用于本端时返回 null
     */
    LuaFunctionContainer adapt(LuaFunctionContainer source);

    /**
     * 保留指定运行环境的显式装配入口。映射的键为 {@code prefix.name}，
     * 同样检查前缀、执行端及调用权限，只允许选用本端注册表中已登记的入口。
     * 不能通过显式装配绕过宿主选择、安装已禁用的函数或改变其他账号的调用身份。
     *
     * @return 成功装载的函数数量
     */
    int assemble(LuaRuntime runtime, Map<String, LuaFunctionContainer> functions);
}

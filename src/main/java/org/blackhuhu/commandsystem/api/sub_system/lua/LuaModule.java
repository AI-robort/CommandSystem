package org.blackhuhu.commandsystem.api.sub_system.lua;

import org.blackhuhu.commandsystem.api.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_assembly.LuaAssembler;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaExecutor;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_kernel.LuaKernel;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaApiHost;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaFunctionRegistry;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.RunSide;

/**
 * 后端的 Lua 子模块。具体实现声明类级版本及 {@code @BackendMethod(key = LuaModule.KEY, side = Side.COMMON)}。
 * 每个逻辑端经 {@code backend.get(LuaModule.KEY, LuaModule.class)} 取得本端实例。
 *
 * <p>后端按 {@link BackendMethod} 选择模块，模块内部按 {@link LuaApiHost} 收集宿主函数。
 * 仅函数注册表解释脚本名，函数不逐个登记成后端指令。
 * 本端首次初始化时准备宿主、执行器和候选核心，调用 {@link LuaAssembler#assemble(LuaModule)}
 * 安装所有可见函数后才允许编译业务页。此时不依赖账号库或页面实例。
 *
 * <p>初始化失败时释放未发布的资源，刷新失败保留上次成功装配。
 * 本端账号和界面共用核心，切换账号、创建 Ref 或关闭页面均不重新装配。
 */
public interface LuaModule extends Module, AutoCloseable {
    /** 后端模块键。 */
    String KEY = "lua";

    /** 当前逻辑端，只允许 CLIENT 或 SERVER。 */
    RunSide side();

    /** 本端的下属函数注册表，自动收集和显式登记共用。 */
    LuaFunctionRegistry functions();

    /** 本端共享的编译与函数安装入口。 */
    LuaKernel kernel();

    /** 本端共享的帧调度器。 */
    LuaExecutor executor();

    /** 停止接收新帧，清理等待与执行现场并释放本端资源。重复关闭无副作用。 */
    @Override
    void close();
}

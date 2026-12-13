package org.blackhuhu.commandsystem.api.sub_system.lua.lua_register;

import org.blackhuhu.commandsystem.api.sub_system.lua.lua_runtime.LuaRuntime;
import org.squiddev.cobalt.LuaValue;

/**
 * 已由宿主注册桥或显式登记方构造的函数容器。每个逻辑端独立装配，
 * 同一端的多个账号和工作线程可以并发调用。容器不能缓存某个账号或界面。
 *
 * <p>装配器按 {@link #runSide()} 和 {@link #runThread()} 适配执行方式，
 * 核心只安装选中的可调用函数。宿主调用时从当前帧注入 {@link LuaFunctionRegistry.Context}。
 */
public interface LuaFunctionContainer {

    /**
     * 函数名：前缀表内的挂载 key（与 {@code @LuaCallable} 方法名同名空间）。
     *
     * @return 函数名（不为空）
     */
    String name();

    /**
     * 执行端声明：装配方进行环境检查的依据。注解路线来自
     * {@code @LuaCallable.runSide()}，手动打包时
     * 显式声明。
     *
     * @return 执行端（SERVER：服务端真实现，客户端挂桩；CLIENT：客户端真实现；
     *         BOTH：两端本地真实现）
     */
    RunSide runSide();

    /**
     * Java 方法的执行线程。注解容器须保留声明并提供可恢复的调用包装；
     * 手写容器声明 MINECRAFT 时也须通过执行器投递纯 Java 调用，不能把 Lua 函数迁到主线程。
     * 缺省 LUA 保持既有手写容器的行为。
     */
    default RunThread runThread() { return RunThread.LUA; }

    /**
     * 转出 Lua 函数：由装配方预先完成逻辑端适配的可调用形态（真方法 / 转发方法）。
     *
     * <p>返回值固定装进 LuaTable 前缀表做成 Lua 函数（挂载 key 为
     * {@link #name()}）。转发方法的挂起/回包唤醒走
     * {@code LuaExecutor.onEvent} 统一原语。
     *
     * <p>虽然为兼容既有实现保留 LuaValue 返回类型，实际返回值必须为可调用函数，
     * 不能是 nil、普通表或字符串；核心应在装载时验证。Java 业务异常应转换为
     * Lua 错误供脚本 pcall 捕获，不能泄漏为终止调度线程的未处理异常。
     *
     * @return Lua 函数（真方法或转发桩，不为 null）
     */
    LuaValue luaFunction();

    /**
     * 供显式装配入口适配已有运行环境。常规自动注册在创建核心时完成，
     * 不依赖账号库。返回的容器只可持有本端共享资源，不能持有某一调用的上下文。
     *
     * @param runtime 目标运行环境
     * @return 已绑定的函数容器
     */
    default LuaFunctionContainer bind(LuaRuntime runtime) { return this; }
}

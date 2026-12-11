package org.blackhuhu.commandsystem.api.backend.lua;

import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaRef;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 将 {@link LuaApiHost} 的实例方法登记到 Lua 方法表。版本跟随宿主类。
 * 普通方法可在业务参数前声明由宿主注入的 {@link LuaFunctionRegistry.Context} 或 {@link LuaRef}，
 * 两者不占脚本参数位。直接注入 Ref 仅适用于本地 Lua 线程，无法提供时拒绝调用。
 *
 * <p>注册桥按 {@link DataCodecRegistry} 校验普通参数及返回类型，支持同步返回和
 * {@code CompletionStage<T>}。无返回值对应零个 Lua 返回值，显式空值对应一个 nil。
 * 整数必须精确且不越界，不能把 nil 当成基本类型的零值。列表作为一个数据参数或返回值，
 * 多返回值由 {@link LuaFunctionRegistry.Handler} 明确给出。拒绝静态方法、同名歧义和不支持的签名。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface LuaCallable {
    /** 非空时覆盖宿主前缀。 */
    String prefix() default "";

    /** 省略时使用 Java 方法名。重载方法需要分别指定不同的 Lua 名称。 */
    String name() default "";

    /**
     * 声明真实执行端。COMMON 在两端本地执行。指定单端时，另一端仅在有相应授权和
     * 转发适配器的情况下装配请求桩，不能在错误的逻辑端执行真实方法。
     */
    Side runSide() default Side.COMMON;

    /** Java 方法或工厂所生成入口的执行线程。 */
    RunThread runThread() default RunThread.LUA;

    /**
     * 为 true 时，方法签名为 {@code LuaFunctionRegistry.Handler method(LuaKernel kernel)}。
     * 注册桥只登记工厂声明，本端初次装配真实方法时才调用工厂。工厂不在每次脚本调用时重建。
     * 生成的 Handler 仍须遵循执行端、线程和权限约束。
     */
    boolean factory() default false;

    enum RunThread {
        /** 当前 Lua 执行片段内调用，不能阻塞或直接访问仅限游戏主线程的状态。 */
        LUA,
        /** 在所属端的 Minecraft 主线程执行 Java 方法。Lua 帧挂起，只传递已转换的数据。 */
        MINECRAFT
    }
}

package org.blackhuhu.commandsystem.api.sub_system.lua.lua_register;

/**
 * RunSide —— Lua API 函数的<b>执行端</b>：决定函数在哪个端的 VM 里执行
 * （装配前缀表时按此值过滤，见 {@link LuaCallable#runSide()}）。
 *
 * <ul>
 *   <li>{@link #SERVER}：服务端真实现；客户端 VM 挂转发桩（调用经网络转接服务端执行）；</li>
 *   <li>{@link #CLIENT}：客户端真实现；服务端表不挂（服务端调用不存在）；</li>
 *   <li>{@link #BOTH}：两端各自本地真实现（纯函数用——零跨端开销）。</li>
 * </ul>
 *
 * <p>与 {@code LuaApiHost.clientOnly}（类加载端，防客户端专属类在专用服务器加载崩溃）
 * 是两层不同的机制。
 */
public enum RunSide {
    CLIENT,
    SERVER,
    BOTH
}

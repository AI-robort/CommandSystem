package org.blackhuhu.commandsystem.api.subsystem.lua;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 与类上直接声明的 {@link Version} 配合，按逻辑端和组名选择 Lua 宿主类。
 * 胜出类须有无参构造器，本端的所有 {@link RegisterLuaFunction} 方法共用一个懒加载实例。
 * 组名在脚本中对应只读表，宿主类本身没有调用入口。
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface RegisterLuaHost {
    /** 脚本中的函数组名，例如 tools。 */
    String value();

    /** COMMON 在客户端和服务端分别参与选版。 */
    Side side() default Side.COMMON;
}

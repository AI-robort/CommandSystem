package org.blackhuhu.commandsystem.api.subsystem.lua;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.LuaFunction;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 登记 {@link RegisterLuaHost} 胜出类直接声明的实例方法。方法随宿主选版。
 * 签名遵循 {@link LuaFunction#function}，只接收参数列表，异步返回结果列表。
 * 实现 LuaFunction 的 function 方法也须显式标注才会登记。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface RegisterLuaFunction {
    /** 方法别名，省略时使用 Java 方法名。完整键为 组名.方法名。 */
    String value() default "";

    /** 默认两个逻辑端均可用。方法只能进一步收窄所属组的端别。 */
    Side side() default Side.COMMON;
}

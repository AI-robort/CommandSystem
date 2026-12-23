package org.blackhuhu.commandsystem.api.subsystem.lua;

import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 类上配合 @Version 注册单个 LuaFunction 或一个有无参构造器的函数组。
 * 函数组直接声明的实例方法也用此注解，签名与 LuaFunction.function 一致，只接收参数列表。
 * 每个逻辑端按类键选版，同一组的方法在本端复用一个懒加载实例。
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
public @interface RegisterLuaFunction {
    /** 类必须提供注册键。组内方法省略时使用 Java 方法名，完整键为 组名.方法名。 */
    String value() default "";

    /** 默认两个逻辑端均可用。方法只能进一步收窄所属组的端别。 */
    Side side() default Side.COMMON;
}

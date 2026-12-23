package org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 标记可通过系统账号无参预热的签发方法。玩家按需读取时使用自己的表和授权。 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Bake {
    /** 参加烘焙的返回键，留空表示所有读取桥。 */
    String[] value() default {};

    /** 仅业务明确保证所有获准账号结果相同时启用。 */
    boolean shared() default false;

    /** 带参读取是否也能使用无参成品。 */
    boolean reuseForArguments() default false;
}

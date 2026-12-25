package org.blackhuhu.commandsystem.api.database.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 登记所属存储的烘焙实例方法。方法名为本存储内的键，方法接收 BakePort 并返回 void。 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Bake {
    /** 相对 cache 的固定成品路径。按最后一个后缀关联本端的文件读取器，首次读取时才加载。 */
    String product();

    /** 旧句柄预热声明的返回键。存储下属方法的注册键始终取方法名。 */
    String[] value() default {};

    /** 保留旧句柄的共享选项。公共成品不得包含账号私有数据。 */
    boolean shared() default false;

    /** 保留旧句柄的参数选项。按键读取不从玩家请求推导成品路径。 */
    boolean reuseForArguments() default false;
}

package org.blackhuhu.commandsystem.api.subsystem.file_save;

import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 将有无参构造器的 FileModule 挂到本端根目录。与类上直接声明的 @Version 配合使用。
 * value 是直属模块键，文件请求中用它作为首段。每个逻辑端按键懒加载一个共享模块。
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface RegisterFileModule {
    String value();
    Side side() default Side.COMMON;
}

package org.blackhuhu.commandsystem.api.subsystem.file_web;

import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 与类上的 @Version 配合，将 FileWebParser 登记为 file_web 的直属子模块。 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface RegisterFileWebParser {
    /** 不带点的后缀，按逻辑端独立选版，忽略大小写。 */
    String value();
    Side side() default Side.COMMON;
}

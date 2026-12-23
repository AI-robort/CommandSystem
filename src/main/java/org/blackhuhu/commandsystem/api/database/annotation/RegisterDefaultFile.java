package org.blackhuhu.commandsystem.api.database.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 登记所属存储的默认文件构建方法。实例方法只接收本轮 ConfigWriter，返回 void。 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface RegisterDefaultFile {
}

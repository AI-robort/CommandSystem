package org.blackhuhu.commandsystem.api.database.registry;

import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 与类上的 @Version 一起使用。按逻辑端和键选版。
 * 实现 {@link DataStorage} 的类登记无参工厂。纯静态句柄组只参与选版和下属方法扫描。
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface RegisterDatabase {
    String value();
    Side side() default Side.COMMON;
}

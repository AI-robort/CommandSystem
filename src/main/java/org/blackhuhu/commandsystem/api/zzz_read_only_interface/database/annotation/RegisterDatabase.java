package org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation;

import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 与类上的 {@code @Version} 一起声明 {@link DataStorage} 的无参工厂。
 * 按逻辑端和工厂键独立选版。句柄通过 {@code @RegisterDataHandle} 单独登记。
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface RegisterDatabase {
    String value();
    Side side() default Side.COMMON;
}

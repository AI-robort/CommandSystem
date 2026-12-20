package org.blackhuhu.commandsystem.api.database.handle;

import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 胜出注册类上的静态签发方法，签名与 {@link DataHandleProvider} 一致。
 * 不使用注册键时也可声明为 DataHandle (DataTable, DataObject)。
 * 仅在所属类和方法共同覆盖的逻辑端生效，同键采用最后登记的方法。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface RegisterDataHandle {
    String value();
    Side side() default Side.COMMON;
}

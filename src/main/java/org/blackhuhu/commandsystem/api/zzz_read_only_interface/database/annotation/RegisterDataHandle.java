package org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation;

import org.blackhuhu.commandsystem.api.database.handle.DataHandleProvider;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 与类上的 {@code @Version} 一起声明一个句柄，按逻辑端和句柄键独立选版。
 * 类中直接声明一个静态 getHandle 方法，签名与 {@link DataHandleProvider} 一致，
 * 或省略中间的 String 参数。可在该方法上标记 {@code @Bake}。
 * 签发时通过传入的数据表选择一个或多个存储，每个权限桥只绑定其中一个操作。
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface RegisterDataHandle {
    String value();
    Side side() default Side.COMMON;

    /** 允许本端调用，拒绝通过玩家连接向服务端申请。例如读取本机配置的句柄。 */
    boolean localOnly() default false;
}

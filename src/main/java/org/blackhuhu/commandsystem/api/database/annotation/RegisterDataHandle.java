package org.blackhuhu.commandsystem.api.database.annotation;

import org.blackhuhu.commandsystem.api.database.handle.DataHandleProvider;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 与类上的 {@code @Version} 一起声明一个句柄，按逻辑端和句柄键独立选版。
 * 类中直接声明一个静态 getHandle 方法，签名与 {@link DataHandleProvider} 一致，
 * 或省略中间的 String 参数。
 * 签发时通过传入的数据表选择一个或多个存储，每个权限桥只绑定其中一个操作。
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface RegisterDataHandle {
    /** 限制申请身份，和逻辑端、是否允许跨端分别判断。 */
    enum Caller {
        /** 不额外限定调用方，由签发方法再筛选允许的数据桥。 */
        BOTH,
        /** 来自玩家绑定或本地 player 表。并不自动表示玩家已拥有服务端账号。 */
        PLAYER,
        /** 仅允许本逻辑端的系统账号。 */
        SYSTEM
    }

    String value();
    Side side() default Side.COMMON;

    /** 未指定时保持原有行为。系统身份只在本端有效。 */
    Caller caller() default Caller.BOTH;

    /** 允许本端调用，拒绝通过玩家连接向服务端申请。例如读取本机配置的句柄。 */
    boolean localOnly() default false;
}

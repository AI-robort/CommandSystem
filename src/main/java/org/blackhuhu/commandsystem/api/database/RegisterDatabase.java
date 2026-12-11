package org.blackhuhu.commandsystem.api.database;

import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 客户端库和服务端库共用的类级注册入口。自动注册按逻辑端及模块键选择
 * {@link org.blackhuhu.commandsystem.api.util.version.Version} 胜出类，
 * 仅导出该类的 {@link DataGetter} 声明。单人游戏也分别装配两个逻辑端。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RegisterDatabase {
    /** 数据模块注册键，用于所属注册表的 has 和 get。 */
    String key();

    /** 数据库归属端，只接受 {@link Side#CLIENT} 或 {@link Side#SERVER}。跨端读取的权威实现归属服务端。 */
    Side side();
}

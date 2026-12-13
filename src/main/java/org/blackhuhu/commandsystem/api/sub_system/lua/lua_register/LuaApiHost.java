package org.blackhuhu.commandsystem.api.sub_system.lua.lua_register;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Lua 子模块的函数宿主声明。与类级 {@link org.blackhuhu.commandsystem.api.util.version.Version}
 * 配套使用。扫描时只保存宿主声明，独立服务端先排除 clientOnly 类，避免触发类加载。
 *
 * <p>同键宿主先按版本整组选择。核心初始化时才解析胜出类的 {@link LuaCallable} 方法，
 * 按目标逻辑端筛选。同一宿主内的单次与监听声明先按 {@link LuaCallable} 合成一个入口。
 * 不同宿主可贡献同一前缀，在同一完整函数名上按版本选择，
 * 同版本冲突应明确报错，不能依赖扫描顺序。没有可用方法的宿主无需实例化。
 *
 * <p>实现须为有可访问无参构造器的具体类。每个逻辑端分别创建宿主，
 * 同一宿主的多个函数复用该实例。宿主可能被多个线程同时调用，不能缓存账号或界面。
 * 宿主声明不自动成为后端指令，也不直接向脚本暴露 Java 对象。
 */
@Documented
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface LuaApiHost {

    /** 宿主版本选择键，留空时采用实现类全限定名。不同宿主可使用相同函数前缀。 */
    String key() default "";

    /** 类内方法的默认前缀，可由各自的 LuaCallable 覆盖。 */
    String prefix() default "";

    /** 物理客户端专属类。逻辑执行端仍按各方法的 runSide 判定。 */
    boolean clientOnly() default false;
}

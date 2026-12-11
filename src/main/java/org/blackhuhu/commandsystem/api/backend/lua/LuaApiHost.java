package org.blackhuhu.commandsystem.api.backend.lua;

import org.blackhuhu.commandsystem.api.util.version.Version;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 声明一组可由 Lua 调用的 Java 实例方法，配合类级 {@link Version} 使用。
 * 扫描阶段只收集声明，选出本端胜出类后只导出其直接声明的 {@link LuaCallable} 方法。
 * 宿主须有可访问的无参构造器，各逻辑端独立装配，不在宿主实例中保存账号私有数据。
 *
 * <p>例如 {@code @LuaApiHost(prefix = "game")} 中标注 {@code @LuaCallable} 的
 * {@code echo} 方法向脚本提供 {@code game.echo(...)}。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface LuaApiHost {
    /** 用于整组宿主的版本选择，省略时使用完整类名。不同宿主可以向同一前缀提供不同方法。 */
    String key() default "";

    /** 方法的默认前缀。为空时每个方法须自行声明前缀。 */
    String prefix() default "";

    /** 物理客户端专属类，独立服务端不加载。逻辑执行端仍由 {@link LuaCallable#runSide()} 决定。 */
    boolean clientOnly() default false;
}

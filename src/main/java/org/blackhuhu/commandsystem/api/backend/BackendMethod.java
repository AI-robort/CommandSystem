package org.blackhuhu.commandsystem.api.backend;

import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 后端模块声明。自动注册根据执行端和模块键比较类级
 * {@link org.blackhuhu.commandsystem.api.util.version.Version}，仅导出胜出类的 {@link Command}。
 * 子模块自行定义内部执行接口，后端注册表只按指令声明分派调用。
 * 实现 {@link BuildModule} 的胜出模块还可接收宿主发起的构建回调，自行选择需要读取的入口。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface BackendMethod {
    /** 后端模块注册键。 */
    String key();

    /**
     * 实现的执行位置。{@link Side#COMMON} 在两端分别装配，允许发起调用的一端就地执行。
     * 跨端契约只为具体执行端和 {@link Command#side()} 不同的声明建立转发入口。
     * 调用端仅需模板等声明信息，独立服务端不得加载客户端实现类。
     */
    Side side();
}

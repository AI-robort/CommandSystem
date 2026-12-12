package org.blackhuhu.commandsystem.api.database.command_system;

import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 在实现 {@link CommandSystemDataRegistry.Registration} 的类上声明一组外部业务数据。
 * 注册类直接标注 {@link Version} 并提供可访问的无参构造器。自动注册桥按逻辑端和组键
 * 选择版本，只在目标端构造胜出类。每组可登记多个业务键。
 *
 * <p>例如客户端的主题注册组可在 register 中调用
 * {@code registry.registerFile("ui.theme", "ui/theme.json")}。若同一文件已有本地缓存，
 * 再调用 {@code registry.registerCache("ui.theme", new ResourceCache.Key("theme", "main"))}。
 * 两种情况下调用方均使用 {@code command.read("ui.theme")}。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RegisterCommandSystemData {
    /** 非空白的注册组键，用于选版，独立于对外读取的业务键。 */
    String key();

    /** COMMON 在客户端和服务端分别装配，不授予远程文件读取权限。 */
    Side side() default Side.COMMON;
}

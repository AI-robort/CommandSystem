package org.blackhuhu.commandsystem.api.sub_system.file_web;

import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 在 {@link WebNodeFactory} 实现类上声明支持的文件后缀，配合类级 {@link Version} 使用。
 * 例如 {@code @Version("1.0.0") @RegisterWebNodeFactory(suffix = "txt")}。
 * 注册桥按逻辑端和规范化后缀选择胜出类。类须提供无参构造器，首次使用时才创建工厂。
 * 扫描期间不读文件、不建节点，创建账号时不重复登记。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RegisterWebNodeFactory {
    /** 单个非空后缀，不带点号或路径分隔符，登记和查找均按 Locale.ROOT 转小写。 */
    String suffix();

    /** COMMON 在客户端和服务端各登记一次。 */
    Side side() default Side.COMMON;
}

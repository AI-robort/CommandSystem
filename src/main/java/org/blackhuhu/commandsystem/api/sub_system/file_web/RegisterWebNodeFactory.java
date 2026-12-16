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

    /**
     * 纯依赖提取器。服务端只从胜出声明取得此类型，无需加载对应的客户端工厂类。
     * 缺省值表示未另行声明。双端安全的工厂可直接复用现有导入解析，确认无依赖的叶节点无需提取器。
     * 对需要专用客户端环境的导入型文件，缺少安全提取器时拒绝发布对应文件图。
     */
    Class<? extends WebNodeFactory.ImportReader> importReader() default WebNodeFactory.ImportReader.class;
}

package org.blackhuhu.commandsystem.api.database;

import org.blackhuhu.commandsystem.api.database.command_system.CacheFiles;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemFiles;
import org.blackhuhu.commandsystem.api.database.command_system.FileRegistration;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.RegisterBuild;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 将带 {@link Version} 的 {@link Module} 注册到文件系统。注册类提供可访问的无参构造器。
 * {@code parent = "command_system"} 声明直属项。实现 {@link FileSource} 的直属项以自己的
 * {@link #key()} 作为文件前缀。{@link CacheFiles} 与 {@link Build} 无文件读取前缀。
 * 普通磁盘根使用 {@link FileModule}。各级目录由 {@link FileRegistration} 声明。
 *
 * <p>处理方法直接挂到文件根或根内的上级模块，沿用根的前缀。
 * 例如 {@code parent = "controlPack", key = "html"} 声明 pages 目录后，
 * 模板 {@code <name>.html} 对应 {@code controlPack:pages/main.html}。
 * 其子项填写 {@code parent = "controlPack:html"}。普通业务键不附加目录。
 * 即使未命中处理方法，也可通过 {@link DatabaseRegistry#readFile} 取得已授权的原文。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RegisterFileMethod {
    /**
     * 直属项填写 {@link CommandSystemFiles#KEY}。根内直接子项填写文件根键。
     * 更深层级填写 {@code 文件根键:直属上级注册键}，
     * 无需填写祖先路径。按逻辑端选版后解析，父项可晚于子项登记。
     * 拒绝缺失的根或上级、非文件根、跨根引用、循环和含空段或多余冒号的声明。
     */
    String parent();

    /** 直属键在文件系统中唯一，处理项键在所属根内唯一。区分大小写，非空白且不含冒号。 */
    String key();

    /**
     * 本项装配端。控制包文件按 Build 本端及公共分区的可达范围读取，目录名不参与分端。
     * COMMON 在两端分别选版和装配，只使用各端自己的文件处理方法，不向对端暴露本地文件。
     */
    Side side();

    /**
     * @deprecated 未迁移的控制包扫描仍使用文件模板。接入 Build 后只依据
     * {@link RegisterBuild#required()} 和指定的逻辑入口检查资格，普通文件处理项不再声明选包条件。
     */
    @Deprecated
    boolean required() default false;
}

package org.blackhuhu.commandsystem.api.database;

import org.blackhuhu.commandsystem.api.database.command_system.CacheFiles;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemFiles;
import org.blackhuhu.commandsystem.api.database.command_system.FileRegistration;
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
 * {@link #key()} 作为文件前缀。{@link CacheFiles} 仅供内部持久化，无文件读取前缀。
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
     * 本项装配端，同时决定控制包检查的文件范围。CLIENT 对应 client/，SERVER 对应 server/。
     * COMMON 在两端分别选版、装配和检查，只使用各端自己的文件处理方法，不向对端暴露本地文件。
     */
    Side side();

    /**
     * 该项是否为所属端的必需项。只用于 controlPack 根内的处理项，包括多级子项。
     * 各层独立声明，父子之间只继承目录。省略时允许缺少本项，其他文件根的读取和建目录规则不变。
     *
     * <p>以本端胜出的注册键为单位。将 {@link RegistrationPath#directory()} 与本项声明的
     * {@link DataGetter#key()} 文件模板合并，用实际读取的匹配顺序判断归属。
     * 该端至少一个合法文件命中本项即满足。不同必需项必须分别满足。
     * 空目录、普通业务查询、子项的文件和未命中模板的文件均不计入。
     * 必需项在其胜出端没有可用文件模板时，注册桥应报告注册键和端并拒绝该声明。
     *
     * <p>服务端仅根据注册元数据和文件条目检查资格，不执行读取方法或触发预热。
     * 具体规则见 {@link org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ServerControlPackCatalog}。
     */
    boolean required() default false;
}

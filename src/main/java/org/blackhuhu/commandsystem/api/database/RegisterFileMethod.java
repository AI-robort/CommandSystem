package org.blackhuhu.commandsystem.api.database;

import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 将带 {@link Version} 的 {@link Module} 登记到指定的 {@link FileModule}。
 * 下属类提供可访问的无参构造器。只在本端根注册表内按键选版、查找和释放，不增加文件前缀。
 * 文件处理方法接收所属根校验过的 {@link FileSource.Snapshot}。即使某个文件没有匹配的处理方法，
 * 仍可通过 {@link DatabaseRegistry#readFile} 按所属根的注册键和相对路径取得原文。
 *
 * <p>例如 {@code parent = "controlPack", key = "html", folder = "pages"}，
 * 方法模板 {@code <name>.html} 对应 {@code controlPack:pages/main.html}。
 * 再注册 {@code parent = "controlPack:html", key = "skin", folder = "themes"}
 * 后，模板 {@code <name>.css} 对应 {@code controlPack:pages/themes/blue.css}。
 * 普通业务键不附加目录。首次访问从根到叶初始化，异步占用和逆序释放见 {@link FileModule}。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RegisterFileMethod {
    /**
     * 直接挂到根时填写数据库注册键。多级归属写作 {@code 根注册键:直属上级注册键}，
     * 无需填写祖先路径。按逻辑端选版后解析，父项可晚于子项登记。
     * 拒绝缺失的根或上级、非文件根、跨根引用、循环和含空段或多余冒号的声明。
     */
    String parent();

    /** 同一根内区分大小写的注册键，非空白且不含冒号。不同根可有同名项。 */
    String key();

    /**
     * 相对于上级的单段目录名。省略时继承上级目录。命名约束见 {@link RegisterDatabase#folder()}。
     * 磁盘根会在初始化时创建该目录。控制包只解析包内相对键，不写入包、资源或展示副本。
     */
    String folder() default "";

    /** 需要在本层额外创建的直属目录，规则同 {@link RegisterDatabase#folders()}，仅适用于磁盘根。 */
    String[] folders() default {};

    /**
     * 本项装配端，同时决定控制包检查的文件范围。CLIENT 对应 client/，SERVER 对应 server/。
     * COMMON 在两端分别选版、装配和检查，只使用各端自己的文件处理方法，不向对端暴露本地文件。
     */
    Side side();

    /**
     * 该项是否为所属端的必需项。只参与 controlPack 根下的资格判断，包括多级子项。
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

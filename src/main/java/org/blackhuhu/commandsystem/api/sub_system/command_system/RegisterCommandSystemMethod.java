package org.blackhuhu.commandsystem.api.sub_system.command_system;

import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.FileModule;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 将带 {@link Version} 的下属类登记到 {@link CommandSystem}，遵循 {@link FileModule} 的约定。
 * 例如类上标注 {@code @RegisterCommandSystemMethod(key = "ui", side = Side.CLIENT)}，
 * 方法上标注 {@code @DataGetter(key = "pages/<name>.html", side = Side.CLIENT)}。
 * 读取 {@code command_system:pages/main.html} 时，文件取自
 * {@code config/command_system/pages/main.html}。保留目录和控制包目录仍不可访问。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RegisterCommandSystemMethod {
    /** 配置根下的子模块键，用于选版和查找。文件路径由 {@link DataGetter#key()} 指定。 */
    String key();

    /** 子模块的装配端。{@link Side#COMMON} 在两端分别装配。 */
    Side side();
}

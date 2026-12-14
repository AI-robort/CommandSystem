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
 * 例如类上标注 {@code @RegisterCommandSystemMethod(key = "ui", folder = "pages", side = Side.CLIENT)}，
 * 方法上标注 {@code @DataGetter(key = "<name>.html", side = Side.CLIENT)}。
 * 读取 {@code command_system:pages/main.html} 时，文件取自
 * {@code config/command_system/pages/main.html}。保留目录和控制包目录仍不可访问。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RegisterCommandSystemMethod {
    /** 配置根下的子模块键，用于选版、查找和声明上级。 */
    String key();

    /**
     * 直属上级的注册键，留空表示直接注册到 {@link CommandSystem}。
     * 仅用于同一文件根内的归属关系，不接收目录路径。上级缺失或形成循环时拒绝装配。
     */
    String parent() default "";

    /**
     * 本层在上级目录下的单段文件夹名，留空继承上级目录。
     * 只写自己的名字，不含祖先路径。命名约束见
     * {@link org.blackhuhu.commandsystem.api.database.RegisterDatabase#folder()}。
     * 文件处理方法的 {@link DataGetter#key()} 相对于本层目录，普通业务键保持原样。
     */
    String folder() default "";

    /** 子模块的装配端。{@link Side#COMMON} 在两端分别装配。 */
    Side side();
}

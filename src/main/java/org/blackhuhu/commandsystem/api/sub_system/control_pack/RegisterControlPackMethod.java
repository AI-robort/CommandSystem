package org.blackhuhu.commandsystem.api.sub_system.control_pack;

import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.FileModule;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 将带 {@link Version} 的下属类登记到 {@link ControlPack}，遵循 {@link FileModule} 的约定。
 * 例如类上标注 {@code @RegisterControlPackMethod(key = "ui", side = Side.CLIENT)}，
 * 方法上标注 {@code @DataGetter(key = "pages/<name>.html", side = Side.CLIENT)}。
 * 读取 {@code controlPack:pages/main.html} 时，文件取自
 * {@code config/command_system/controlpacks/<当前包>/pages/main.html}。
 * 选包由当前账号的绑定决定，未选包时不回退到配置根。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RegisterControlPackMethod {
    /** 控制包根下的子模块键，用于选版和查找。文件路径由 {@link DataGetter#key()} 指定。 */
    String key();

    /** 子模块的装配端。{@link Side#COMMON} 在两端分别装配。 */
    Side side();
}

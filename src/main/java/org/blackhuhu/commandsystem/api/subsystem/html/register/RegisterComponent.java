package org.blackhuhu.commandsystem.api.subsystem.html.register;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.HtmlComponent;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 与类上直接声明的 {@link Version} 配合，按组件键选出 {@link HtmlComponent} 实现。 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface RegisterComponent {
    /** {@return 组件键，例如 {@code text}} 可以和绘制方法同名。 */
    String value();
}

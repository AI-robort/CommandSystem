package org.blackhuhu.commandsystem.api.subsystem.html.register;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.CssProperty;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 与类上直接声明的 {@link Version} 配合，按 CSS 属性键选出 {@link CssProperty} 实现。 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface RegisterCss {
    /** {@return 属性键，例如 {@code color} 或 {@code background-color}} */
    String value();

    /** {@return 当前节点没有显式值时，是否从父节点继承} */
    boolean inherited() default false;

    /** {@return 属性生效时启用的排布方法键} 纯颜色变化无需排布。 */
    String[] layouts() default {};
}

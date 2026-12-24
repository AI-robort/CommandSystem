package org.blackhuhu.commandsystem.api.subsystem.html.register;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.ScopeMethod;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 与类上直接声明的 {@link Version} 配合，按作用域键选出 {@link ScopeMethod} 实现。 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface RegisterScope {
    /** {@return 控制内容展开的属性键，例如 {@code if} 或 {@code for}} */
    String value();
}

package org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation;

import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 与类级 @Version 一起登记 BackendMethod。side 为执行端，COMMON 在两端分别选版、本地调用。 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RegisterBackend {
    String key();
    Side side();
}

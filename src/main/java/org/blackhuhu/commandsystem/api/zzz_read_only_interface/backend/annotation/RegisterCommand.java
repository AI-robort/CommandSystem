package org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation;

import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 下属指令随上级选版。side 指定允许发起本次调用的 CLIENT 或 SERVER。 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface RegisterCommand {
    /** 完整模板，例如 {@code unit set <id:long> [items] {options}}。 */
    String template();
    Side side();
}

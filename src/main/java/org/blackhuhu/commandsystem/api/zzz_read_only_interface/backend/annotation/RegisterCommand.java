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
    /** 按整条调用链的原始身份授权，与发起端及执行端相互独立。 */
    enum Caller {
        /** 只允许已核验的玩家，包括由玩家发起的子调用。 */
        PLAYER,
        /** 只允许本端系统，网络请求不能取得此身份。 */
        SYSTEM,
        /** 允许以上两种身份，仍须满足逻辑端和连接限制。 */
        BOTH
    }

    /** 完整模板，例如 {@code unit set <id:long> [items] {options}}。 */
    String template();
    Side side();

    /** 省略时保持原调用范围。匹配到受限指令时直接拒绝，不再回退到其他模板。 */
    Caller caller() default Caller.BOTH;
}

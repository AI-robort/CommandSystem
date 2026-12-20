package org.blackhuhu.commandsystem.api.zzz_read_only_interface.database;

import java.util.UUID;

/** 申请句柄时的调用身份。 */
public sealed interface CallIdentity {
    /** 玩家身份证。网络请求的身份由服务端根据实际连接确定。 */
    @FunctionalInterface
    non-sealed interface PlayerIdentity extends CallIdentity {
        /** 返回申请句柄时取得的玩家 UUID，不能为空。 */
        UUID playerUuid();
    }

    /** 系统身份证。仅供本端内部调用，不允许通过网络传递。 */
    non-sealed interface SystemIdentity extends CallIdentity {
    }
}

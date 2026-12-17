package org.blackhuhu.commandsystem.api.database.identity;

import org.blackhuhu.commandsystem.util.Side;

import java.util.Optional;
import java.util.UUID;

/**
 * 数据库依据本端已核验的玩家或本地会话签发的只读身份证。业务只能读取身份信息，
 * 不能指定玩家、切换账号或取得玩家实例。身份证不持有调用栈，也不随业务数据跨端传输。
 *
 * <p>数据库内部核验签发实例、原会话及账号绑定代次。自行实现此接口或复制公开字段
 * 不能取得访问权。断连、切号、所属数据库关闭或原访问范围失效后，旧证及其句柄失效。
 * 重连或切回同一账号也不会恢复旧证。跨端请求由接收端按真实连接重新确认身份。
 */
public interface DatabaseIdentity {
    /** 签发身份证的逻辑端，只能是 CLIENT 或 SERVER。单机两端也不能互用。 */
    Side side();

    /** 已核验的玩家 UUID。服务端玩家身份必有值，客户端尚无玩家时为空。 */
    Optional<UUID> playerId();

    /** 签发时绑定的账号 UUID。未绑定时为空，不能访问任何账号存储。 */
    Optional<UUID> accountId();
}

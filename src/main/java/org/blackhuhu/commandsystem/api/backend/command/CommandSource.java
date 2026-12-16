package org.blackhuhu.commandsystem.api.backend.command;

import org.blackhuhu.commandsystem.api.backend.Command;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Optional;
import java.util.UUID;

/**
 * 宿主为一次调用绑定的来源。身份由种类和主体标识共同确定。
 * 宿主另行持有签发它的服务器、原连接或 AI 生命周期以及账号绑定代次。
 * 仅复制这些公开字段无法取得调用资格。网络、脚本和指令参数均不能指定来源。
 *
 * <p>真实玩家可以从客户端发起请求，也可以通过服务端绑定的脚本发起调用。
 * 虚拟玩家和系统只能由服务端宿主发起。断线重连、切号后切回原账号、
 * AI 失效或服务器关闭均使原来源失效。内部调用继承原来源和发起端，不得升级为系统身份。
 * 客户端的本地绑定仅在原会话或界面内有效，跨端时服务端从实际连接重新建立来源。
 */
public interface CommandSource {
    enum Kind {
        /**
         * 客户端范围的来源，由宿主持有原界面或本地会话，不能用于服务端鉴权。
         * 来自服务端的客户端调用绑定原连接，side 为 SERVER，不继承当前界面。
         */
        LOCAL,
        /** 由原连接确认的真实玩家。 */
        PLAYER,
        /** 由服务端 AI 宿主确认的独立主体，只使用自己的授权。 */
        VIRTUAL_PLAYER,
        /** 当前逻辑服务端持有的系统身份，允许的操作范围由服务端决定。 */
        SYSTEM
    }

    /** 实际发起调用的逻辑端，与 {@link Command#side()} 核对，不能为 COMMON。 */
    Side side();

    /** 当前执行端确认的主体种类。 */
    Kind kind();

    /** 玩家或虚拟玩家的 UUID。系统和客户端本地来源返回 null。 */
    UUID id();

    /**
     * 发起时已绑定的账号。首次选包前可为空，空值不授予任何账号的读写权限。
     * 需要账号的操作必须核验原绑定，不能临时借用当前在线玩家的账号。
     */
    Optional<UUID> accountId();
}

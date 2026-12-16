package org.blackhuhu.commandsystem.api.backend.command.transport;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer;

import java.util.Map;
import java.util.UUID;

/**
 * PLAY 连接内的完整指令消息。传输层将消息封装成 {@link DataObject}，复用
 * {@link DataObjectCodec} 和 {@link DataObjectTransfer}。只有重组并校验成功的消息才能分发。
 * 请求与订阅编号按会话和发起方向分别管理，两端同时使用相同编号互不影响。
 * 记录中的集合及业务数据由发送方在交付传输层前隔离为只读快照。
 */
public sealed interface CommandMessage {
    /** 由服务端为当前连接和绑定签发的会话标识。仅用于关联，不能作为授权凭据。 */
    UUID sessionId();

    /**
     * 服务端向客户端开启会话。只接受当前真实连接上更新的一代，重复消息不得清空在途请求。
     * 双方先核对本地数据库已确认的绑定，再交换清单。尚未建号可有会话，但无账号访问权。
     *
     * @param sessionId 新会话的唯一标识，重连、切号或切包后更换
     * @param generation 本连接内递增的会话代次
     * @param accountEpoch 服务端账号绑定代次，未建号时为零
     * @param packVersion 服务端确认的选包版本
     */
    record Open(UUID sessionId, long generation, long accountEpoch, long packVersion) implements CommandMessage {}

    /**
     * 执行端发布本端允许对方发起的完整清单。仅接受当前会话内更新的版本。
     * 按本端声明核对后原子替换，禁止仅凭收到的清单新增本地调用权限。
     *
     * @param sessionId 当前会话
     * @param revision 本发布端在当前会话内递增的清单版本
     * @param routes 执行端分配的入口标识到公开声明的只读映射，未更换的入口保持原标识
     */
    record Catalog(UUID sessionId, long revision, Map<UUID, CommandRoute> routes) implements CommandMessage {}

    /**
     * 调用端提交一次请求。执行端重新匹配和绑定原文，必须命中 routeId 固定的本地入口。
     * 未命中、已替换或方向不符时拒绝，禁止回退到其他入口或再次转发。
     *
     * @param sessionId 当前会话
     * @param requestId 从 1 开始递增，每次调用或刷新分配新编号，重发沿用原编号，耗尽时换会话
     * @param routeId 对端清单中的入口标识
     * @param input 完整原始指令文本，不附加调用者、界面或账号字段
     * @param subscriptionId 单次调用为零，首次监听使用该次 requestId，后续刷新复用该订阅编号
     */
    record Request(UUID sessionId, long requestId, UUID routeId, String input,
                   long subscriptionId) implements CommandMessage {}

    /**
     * 执行端对一次请求的最终回执。成功须已提交根帧，登记了提交后动作时等待其最终结果。
     * 请求已入队、分段已收齐和监听置脏均不产生额外成功回执。
     *
     * @param sessionId 原请求会话
     * @param requestId 原请求编号
     * @param subscriptionId 原请求订阅编号，失败也须原样回传
     * @param revision 本次查询已覆盖的订阅变更序号，单次调用或失败时为零
     * @param result {@link BackendRegistry#execute(String)} 的完整 code、message、data 回执
     */
    record Reply(UUID sessionId, long requestId, long subscriptionId, long revision,
                 DataObject result) implements CommandMessage {}

    /**
     * 执行端通知调用端刷新。只传订阅编号和递增的变更序号，不携带业务数据。
     * 早于首次成功回执到达的信号暂存，合并重复信号时保留最大序号。
     */
    record Dirty(UUID sessionId, long subscriptionId, long revision) implements CommandMessage {}

    /**
     * 调用端主动退订。撤销该订阅及其在途刷新，重复退订无副作用。
     * 即使请求尚未重组完成也要保留退订记录，迟到的请求不得复活旧订阅。
     */
    record Cancel(UUID sessionId, long subscriptionId) implements CommandMessage {}

    /**
     * 执行端撤销订阅。调用端结束仍在等待的查询并释放监听，迟到回执不得再次交付。
     * reason 仅允许 FORBIDDEN、COMMAND_DISABLED 或 UNAVAILABLE。
     */
    record Revoked(UUID sessionId, long subscriptionId, BackendRegistry.Code reason) implements CommandMessage {}
}

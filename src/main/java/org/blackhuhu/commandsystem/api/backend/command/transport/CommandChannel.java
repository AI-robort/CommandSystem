package org.blackhuhu.commandsystem.api.backend.command.transport;

import net.minecraft.server.level.ServerPlayer;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry;
import org.blackhuhu.commandsystem.api.backend.Command;
import org.blackhuhu.commandsystem.api.backend.command.CommandDispatcher;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

/**
 * 一条 PLAY 连接、一次绑定的双向指令通道。服务端按玩家连接隔离，客户端只保留当前连接。
 * 由 {@link BackendRegistry.Networked} 与网络宿主持有。业务仍调用 {@link BackendRegistry#execute}
 * 或 {@link Command.Watch#execute}，不能通过业务参数指定通道、目标连接或调用身份。
 */
public interface CommandChannel extends AutoCloseable {
    /** 网络宿主在真实连接上提供的本地能力。仅在本端主线程使用，不能从消息反序列化。 */
    interface Peer {
        /** 原连接、监听器、逻辑端及绑定代次是否仍然有效。失效后不能切换到重连后的连接。 */
        boolean active();

        /** 服务端从原连接取得当前在线玩家，客户端返回空。服务端无法确认玩家时拒绝调用。 */
        Optional<ServerPlayer> player();

        /**
         * 将一条完整消息交给原连接发送。请求、回执、清单、通知和退订共用此出口。
         * 发送前冻结消息并复核原绑定。失败须报告给通道，不能改用其他连接重发。
         */
        void send(CommandMessage message);
    }

    enum State {
        /** 已绑定，等待双方的公开声明核对完成。 */
        NEGOTIATING,
        /** 可向协商成功的对端入口发送新请求。 */
        READY,
        /** 等待项与订阅已释放，不能恢复。 */
        CLOSED
    }

    /** 本端逻辑位置，只能是 CLIENT 或 SERVER。 */
    Side localSide();

    /** 建立通道时固定的会话及绑定版本。 */
    CommandMessage.Open binding();

    /** 当前状态，可跨线程查询。 */
    State state();

    /**
     * 本端当前可调用的对端入口只读快照，按对端签发的入口标识索引。
     * 只包含两端声明一致的跨端指令。尚未就绪或已关闭时返回空映射。
     */
    Map<UUID, CommandRoute> routes();

    /**
     * 转发桩提交一次异步调用。请求登记先于发包，切换线程时保留原始来源。
     * 仅接受本通道中仍有效且与原文完整匹配的入口。调用者不等待游戏线程或网络线程。
     *
     * <p>非空标记仅在入口支持监听时建立订阅。首次成功后激活，刷新沿用原标记、
     * 原入口和原文，每次分配新的请求编号。普通指令只执行一次，禁止因传入回调而重放。
     * 同一订阅的刷新按顺序进行，已在途时合并变更信号。
     *
     * @param routeId 本次匹配时取得的对端入口标识，失效后不得重新匹配同名入口
     * @param input 完整指令原文
     * @param dirty 调用方持有的本地脏标记，null 表示仅取一次结果
     * @return 一次完整的统一回执。失败也正常完成，保留对端状态，禁止二次包装。
     *         超时或断连返回 UNAVAILABLE，无法据此断定对端是否已提交，不自动重试
     */
    CompletionStage<DataObject> send(UUID routeId, String input, DirtyMarkTransfer dirty);

    /**
     * 本端主线程接收经原连接重组的消息。Open 由网络宿主在建通道时处理。
     * 核对会话、方向、入口和请求归属后，入站请求在执行端重新建帧，服务端经
     * {@link CommandDispatcher.Remote#executeRemote} 排队。完成后由通道发送唯一的最终回执。
     * 重复请求只复用在途状态或已缓存的回执。初次发送、重发及通知前都要复核原绑定和数据可见范围。
     * 无法确认缓存内容仍可交付时，保留去重记录并拒绝交付，禁止重新执行业务。
     * 迟到回执、重复回执和过期通知不得唤醒新调用。客户端回执不能作为服务端授权依据。
     */
    void receive(CommandMessage message);

    /**
     * 按本地标记对象身份撤销出站监听，包括尚未交付首次回执的监听。
     * 先停止本地投递，再通知对端释放订阅和句柄。幂等，不替调用方置净。
     */
    void unwatch(DirtyMarkTransfer dirty);

    /**
     * 每刻在本端主线程处理声明变更、合并的脏通知、超时和弱引用清理。
     * 入口替换或授权失效时主动撤销受影响的订阅。原绑定失效时关闭整个通道。
     */
    void tick();

    /**
     * 幂等关闭。拒绝新请求，以 UNAVAILABLE 结束尚未完成的本地等待，撤销双向监听，
     * 释放历史回执和在途分段。已经提交的远端修改不受影响。
     */
    @Override
    void close();
}

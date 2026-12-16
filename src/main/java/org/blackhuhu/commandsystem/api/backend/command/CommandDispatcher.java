package org.blackhuhu.commandsystem.api.backend.command;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandMessage;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.command.CommandFrameStore;

import java.util.concurrent.CompletionStage;

/**
 * 逻辑服务端的指令分发入口。各来源共用本服的有界根请求队列和 {@link CommandFrameStore}。
 * 主线程按入队顺序处理，只在完整指令之间检查每刻预算。Lua 调用帧仍由本端多个工作线程调度，
 * 不占用指令帧等待脚本恢复或异步结果。
 */
public interface CommandDispatcher extends AutoCloseable {
    /** 服务端网络入站扩展。跨端请求与本服请求共用原有队列和执行预算。 */
    interface Remote extends CommandDispatcher {
        /**
         * 只接受当前通道已核对且首次受理的客户端请求。来源由本服从真实连接签发，
         * 必须是从 CLIENT 发起的在线玩家。收包和出队时均核对原连接、会话与入口标识。
         * 按原文重新匹配并校验参数，禁止命中本地私有入口、同名替换项或转发桩。
         *
         * <p>授权由正常指令帧和数据库句柄完成。对需要回传的同步结果，在根帧提交前
         * 确认整个回执符合传输限制。提交后动作返回的最终结果单独校验，失败不能重放指令。
         *
         * @param source 本服绑定的玩家来源，不能由网络消息反序列化
         * @param request 原会话、入口、指令文本及关联编号
         * @param dirty 执行端为本次订阅持有的独立本地标记，单次调用传 null
         * @return 本次调用的完整统一回执，交给原通道关联请求编号并发送
         */
        CompletionStage<DataObject> executeRemote(CommandSource source, CommandMessage.Request request,
                                                 DirtyMarkTransfer dirty);
    }

    enum State {
        /** 接收请求。 */
        OPEN,
        /** 存储故障，停止处理，等待宿主恢复后重新装配。 */
        FAILED,
        /** 已关闭，不再接收请求。 */
        CLOSED
    }

    /** 当前分发器状态，可跨线程读取。 */
    State state();

    /**
     * 可跨线程提交。出队确认原连接或宿主身份，匹配入口、绑定参数后立即创建 CHECKING 帧。
     * 复核来源、逻辑端和入口，通过后进入 OPEN。是否声明帧参数只影响注入。
     * 调用数据库时，宿主把当前帧交给签发方法，由存储逐桥筛选目标。未申请句柄不能调用桥。
     * 根帧与子帧在一次主线程任务中完成，禁止持有帧跨越异步等待。
     *
     * <p>提交前复核根帧和已合并子帧各自的原绑定、所用桥的授权目标和依赖版本。
     * 任一已合并分支复核失败，整批不发布。对需传输的同步结果，
     * 先确认可以交付再提交。授权失效返回 FORBIDDEN，业务拒绝、版本冲突或处理异常返回 EXECUTION_FAILED。
     * 异步结果只交付给仍有效的原调用方，不能因重连、切号或权限变化改投其他来源。
     * 开帧、回写或丢弃发生存储故障时返回 INTERNAL 并停止后续分发。队列满、已关闭或故障中的
     * 新请求返回 UNAVAILABLE。提交前拒绝时丢弃已打开的帧，禁止以其他来源自动重试。
     *
     * @param source 由本服宿主签发的来源，拒绝自行构造或跨服复用的来源
     * @param input 完整指令文本
     * @param dirty 本端的只读查询标记，可为空。每次刷新按原来源和原入口重新开帧鉴权
     * @return 与 {@link BackendRegistry#execute(String)} 相同的一次异步回执
     */
    CompletionStage<DataObject> execute(CommandSource source, String input, DirtyMarkTransfer dirty);

    /** 关闭或故障后，活动帧已结束且待处理请求均已收到回执时完成。主线程不得阻塞等待。 */
    CompletionStage<Void> termination();

    /** 幂等停止接收，结束排队请求及未完成的回执等待，正在处理的帧按实际结果收尾。 */
    @Override
    void close();
}

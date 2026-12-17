package org.blackhuhu.commandsystem.api.backend.command;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry;
import org.blackhuhu.commandsystem.api.database.bridge.DataHandle;
import org.blackhuhu.commandsystem.api.database.identity.DatabaseIdentity;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/**
 * 每次指令调用都由执行端宿主先绑定来源并建帧，再检查入口。正式调用、内部调用和监听刷新
 * 各有自己的帧。子帧继承原始调用者，单独匹配、鉴权和暂存。帧仅在指令系统内使用，
 * 向数据库申请句柄时只传本端数据库签发的身份证、完整键和请求。
 * 只有服务端宿主能通过 {@link CommandFrameStore} 发布根帧中的权威数据。
 *
 * <p>业务操作限本端主线程且当前帧处于 OPEN。父帧在子调用期间暂停，不能借父帧写入。
 * 子调用交给父帧的结果只在本次处理内有效。根帧成功提交后才交付外部成功回执。
 * 帧终止后释放运行时引用。合并的检查记录与暂存值由父帧接管。
 */
public interface CommandFrame extends CommandContext {
    enum State {
        /** 已固定调用者与参数，仅允许鉴权。 */
        CHECKING,
        /** 正在检查条件或暂存修改。已记录失败的帧只能丢弃。 */
        OPEN,
        /** 子帧的暂存值和复核记录已交给父帧，尚未对外发布。 */
        MERGED,
        /** 已冻结修改，正在回写。 */
        COMMITTING,
        /** 已完整发布，或只读帧成功结束。 */
        COMMITTED,
        /** 业务拒绝、权限失效或执行失败，暂存结果已释放。 */
        DISCARDED,
        /** 存储操作故障，等待宿主确认数据一致性。 */
        FAILED
    }

    /** 首次失败的非成功状态和可公开说明，内部异常只留在服务端。 */
    record Failure(BackendRegistry.Code code, String message) {}

    /** 本次指令帧的唯一标识，独立于网络请求和订阅标识。 */
    UUID id();

    /** 根帧标识。根帧自身与 id 相同。 */
    UUID rootId();

    /** 直接父帧标识。根帧返回空，不向子帧开放父帧的写入入口。 */
    Optional<UUID> parentId();

    /** 根帧为零。深度、总调用次数和批次大小受同一根请求的预算约束。 */
    int depth();

    /** 开帧时本端已发布版本的只读快照，帧内固定。服务端子帧继承根帧基准版本。 */
    Stamp baseStamp();

    /**
     * 取得本次调用原绑定的数据库身份证。子调用沿用同一身份，不能从参数或目标玩家取证。
     * @throws SecurityException 没有可用的数据库身份或原绑定已失效
     * @throws IllegalStateException 当前帧未开放、暂停或已结束
     */
    DatabaseIdentity identity();

    /**
     * 当前帧的句柄申请入口。例如 {@code database().open(identity(), "entity:selection", request)}。
     * 子帧使用自己的入口，按调用模式读取暂存数据。不能用外部入口绕过本帧的身份及只读限制。
     * @throws IllegalStateException 未获准、当前帧不在栈顶或已失效
     */
    DataHandle.Access database();

    /** 当前生命周期状态。 */
    State state();

    /** 本帧的首个失败记录。捕获异常不能恢复本帧的提交资格。 */
    Optional<Failure> failure();

    /** 批量子调用的处理方式。 */
    enum Mode {
        /** 按顺序合并，下一项可读前一项结果。首个失败向父帧传播，停止后续调用。 */
        SERIAL,
        /** 各分支从同一父视图开始。跳过目标无权项，按输入顺序合并其余项。 */
        PARALLEL
    }

    /**
     * 在当前服务端调用栈压入一条子指令，完成后出栈。只允许同端同步入口，不走根队列。
     * 跨端转发入口不能作为同步子指令。若需后续跨端动作，须在根帧提交后异步发起，
     * 接收端独立开根帧。远端失败不能回滚本端已经提交的修改。
     * 子帧继承来源和只读限制，逐条鉴权。成功仅合并到当前帧，失败丢弃子帧的全部暂存值。
     * 调用方可读取回执后跳过普通失败，或调用 {@link #propagate(DataObject)} 向上传递。
     * 来源失效、存储故障、合并冲突和预算耗尽直接终止根请求，禁止捕获后继续提交。
     *
     * @return 一条包含 code、message、data 的只读回执。SUCCESS 只表示本子调用成功
     */
    DataObject call(String input);

    /**
     * 按指定策略处理一批独立子帧。并行分支拥有各自的逻辑栈和暂存视图，只跳过可单独
     * 归因于目标的 FORBIDDEN。空批次拒绝，全部无权时记录本帧失败 FORBIDDEN 并中止。
     * 返回的结果保留被跳过项，汇总时不得把其计入成功项。
     *
     * @return 按输入顺序排列的已处理项回执。整体失败时记录本帧失败并中止调用
     */
    List<DataObject> callAll(List<String> inputs, Mode mode);

    /**
     * 将本帧直接子调用的失败回执记为本帧失败并中止。沿用原状态码和安全说明。
     * @throws IllegalArgumentException 非本帧的子调用回执或成功回执
     * @throws IllegalStateException 已记录失败
     */
    void propagate(DataObject reply);

    /**
     * 因资源不足等业务条件拒绝本帧。记录 EXECUTION_FAILED，保留已有首因。
     * @param message 可向调用方公开的拒绝说明
     * @throws IllegalStateException 记录拒绝后立即中止当前调用
     */
    void reject(String message);

    /**
     * 仅根帧可登记一个提交成功后才启动的异步动作。指令方法须直接返回本方法给出的完成阶段。
     * 分发器先结束帧，再在主线程调用 start 一次，后续指令无需等待动作完成。
     * 动作只能捕获独立参数，不能保留帧、数据视图或玩家实例。新的权威写入须重新鉴权开帧。
     *
     * @return 本次指令唯一的异步业务结果。帧丢弃或提交失败时不启动动作并结束等待。
     *         启动或执行失败时回执为 EXECUTION_FAILED，已提交的数据保持有效
     * @throws IllegalStateException 子帧、只读帧、重复登记或帧已失效。在活动帧中违规同时记录失败
     */
    CompletionStage<DataObject> afterCommit(Supplier<? extends CompletionStage<DataObject>> start);
}

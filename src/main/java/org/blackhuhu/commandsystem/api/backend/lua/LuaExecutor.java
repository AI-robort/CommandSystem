package org.blackhuhu.commandsystem.api.backend.lua;

import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaCodeLibrary;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaRef;

import java.util.Optional;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/**
 * 一个逻辑端内的 Lua 调度器。代码库登记未结束的调用，执行器管理就绪队列、时间片和等待关系。
 * 同一 Ref 的外部调用按提交顺序执行，前一帧挂起时后续调用仍排队。同一帧每次只能由一个线程执行。
 * 不同账号的代码库轮流取得执行机会。请求排队时只保留提交时的绑定和参数，不创建协程。
 *
 * <p>不同 Ref 的私有计算可并行。页级可变共享数据的相关读写由本端串行队列协调，
 * 无法安全分离的操作按串行方式执行。禁止占着共享数据的执行权等待网络或 Minecraft 主线程。
 * 时间片耗尽后重新排队，累计执行超限时以失败结束，挂起等待期间不占用工作线程。
 *
 * <p>每次等待单独关联一次结果。异步完成、超时、取消中最先到达的事件结束该次等待，
 * 其余事件失效。不能只用 {@link LuaRef.Invocation#callId()} 唤醒帧，同一调用可能多次等待，
 * 读档重跑也会沿用该标识。挂起后恢复原协程、逻辑栈和版本，不重新调用入口函数。
 */
public interface LuaExecutor {
    /** 帧的运行期状态，不写入存档。 */
    enum State {
        /** 已登记，等待前序调用完成或空闲执行现场。 */
        QUEUED,
        /** 已取得执行资格，等待首次运行、继续时间片或恢复协程。 */
        READY, RUNNING, SUSPENDED, DONE, FAILED, CANCELLED
    }

    /**
     * 由 {@link LuaRef#call(String, DataValue...)} 内部提交一次调用。
     * 业务方直接调用 Ref 即可。读档重跑也走相同入口，但使用原调用标识和一份全新的执行现场。
     *
     * <p>通过 {@link LuaRef.ValueNode#ownerRef()} 定位根模板和私有值树。在同一安全边界内
     * 校验所属核心、库、Ref、目标路径和版本戳，固定当前已发布的根版本及全部依赖的执行资源、
     * 值树和目标节点。排队或挂起后沿用帧的绑定，不能重新查询模板的最新版本。
     * 在帧可运行前向所属库登记原始请求。执行现场已满时继续排队，挂起只释放线程，保留现场。
     * 达到独立的请求接收限额时同步拒绝，不阻塞调用线程，也不留下登记或版本持有。
     * 正常返回、未捕获的异常、执行超限或取消后，先清理等待、协程及版本引用，
     * 从库的未完成清单中移除本次调用，再完成结果并放行下一帧。
     *
     * @param target 本次调用的具体值节点，可为根节点或任一导入分支
     * @param invocation 未经脚本修改的入口、函数名和参数
     * @throws IllegalArgumentException 目标、版本或请求不匹配
     * @throws IllegalStateException 核心或 Ref 已关闭、调用已在执行或超过接收限额
     */
    LuaRef.Frame submit(LuaRef.ValueNode target, LuaRef.Invocation invocation);

    /** 查询本执行器接收的帧。终态可以在执行现场清理后查询，其他执行器的帧拒绝查询。 */
    State state(LuaRef.Frame frame);

    /** 当前线程正在执行的帧。挂起或退出执行片段时解除绑定，非执行线程返回空。 */
    Optional<LuaRef.Frame> currentFrame();

    /** 当前调用栈顶的值节点。跨页调用时可能不同于帧最初的目标，返回或恢复时按逻辑栈还原。 */
    Optional<LuaRef.ValueNode> currentNode();

    /**
     * 在指定库的安全边界执行一次短操作，例如发布候选版本或取得存档快照。
     * 操作期间该库没有正在运行的脚本片段，已挂起的帧保留原有版本和执行位置。
     * 操作不得挂起或阻塞等待同一执行器。失败通过返回阶段传递。
     */
    <T> CompletionStage<T> atBoundary(LuaCodeLibrary library, Supplier<T> operation);

    /**
     * 为当前帧创建按游戏刻计时的等待，可作为异步宿主方法的完成条件。
     * 零表示让出本次执行机会，不能在当前调用栈内递归恢复。负数非法。
     * 等待只属于本次运行，跨存档重新调用时重新计时。
     */
    CompletionStage<Void> delay(long ticks);

    /** 由所属逻辑端每个游戏刻调用一次，完成到期的定时等待。只唤醒条件已满足的帧。 */
    void tick();

    /**
     * 请求取消一帧。已接受取消或已结束时返回 false。运行中的帧在安全点退出，
     * 已提交到游戏主线程且生效的操作不因取消自动撤销。
     */
    boolean cancel(LuaRef.Frame frame);

    /** 取消指定 Ref 的所有排队、运行和挂起帧，返回本次新接受的取消数。 */
    int cancelFrames(LuaRef owner);
}

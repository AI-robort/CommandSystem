package org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor;

import org.blackhuhu.commandsystem.api.sub_system.lua.lua_code_library.LuaCodeLibrary;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaRef;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.RunSide;

import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/**
 * 每个逻辑端一个执行器，共用本端唯一的核心和 Cobalt LuaState。
 * 集成服务器和客户端各有独立的工作池、串行线程和 Minecraft 主线程。
 *
 * <p>不同 Ref 的私有计算可并行。同一 Ref 的外部调用按接收顺序排队，
 * 只有队首可取得执行现场。挂起让出线程但保留现场及队首位置，终态清理后才放行下一帧。
 * 各账号代码库轮流取得执行机会，新调用与已唤醒的帧交替调度。
 * 默认的 1,024 个现场中，服务端单库最多占 992 个，给其他账号留出 32 个。
 * 跳过已达上限的库，不阻塞其他库首次运行或已有现场恢复。客户端单库可用全部现场。
 *
 * <p>工作线程只在执行片段内绑定帧。帧独占根协程、当前协程、中断标志、
 * 逻辑调用栈与值节点路由。原协程可在任一空闲工作线程恢复。
 * 进入共享 VM 前必须确保 Cobalt 对当前协程与中断状态的访问均已按帧隔离，
 * 普通 ThreadLocal 只能定位当前帧。缺少必要的 Mixin 时拒绝启动并行执行。
 *
 * <p>读取或写入受保护的页级可变上值前先暂停原协程，按 FIFO 交给本端唯一的
 * Lua 串行线程，从原指令继续。检查、计算和写回是一次完整操作。
 * 仅在能确认操作结束时移回工作池，否则串行执行到入口返回。
 * 无法确认归属的数据须串行处理或在发布时拒绝。
 * 串行段内推迟普通抢占，禁止向外等待、提交指令或调用未经确认可安全串行执行的宿主。
 * 进入前按页身份去重，备份本帧可达各页的可变共享数据。禁止将本帧的导入代理和
 * 方法包装留在共享上值中。违规、取消、未捕获错误或超出硬预算时恢复本段备份。
 * 已结束的串行段、Ref 私有值和宿主副作用不回滚，后续结果转换失败也不重开已结束的段。
 *
 * <p>等待 Command、定时器、事件或主线程结果前须释放共享访问权。
 * Minecraft 主线程只执行 Java 宿主操作，参数和返回值使用脱离 VM 的快照。
 * 每次等待独立登记，通过 {@link #onEvent} 投递结果，不使用邮箱或线程身份唤醒。
 * 端关闭时停止接收、取消排队及挂起帧，清理等待和定时任务，运行片段在安全点退出。
 */
public interface LuaExecutor {

    /** 本端只能为 CLIENT 或 SERVER。 */
    RunSide side();

    /** 并行工作线程数，不计 Lua 串行线程和 Minecraft 主线程，不随账号或 Ref 数量增长。 */
    int workerCount();

    /**
     * 仅返回此线程当前绑定的帧。工作池与串行线程都按执行片段绑定，
     * 片段外、其他逻辑端或外部线程调用返回 null。调用者身份由帧及所属会话决定。
     */
    LuaFrame currentFrame();

    /**
     * 兼容旧版取得端内唯一的 Lua 串行线程。并行工作线程也能持有激活帧。
     *
     * @return 专用串行线程
     * @throws IllegalStateException 执行器尚未就绪
     * @deprecated 通过 {@link #currentFrame()} 取得调用上下文，通过 {@link #atBoundary} 提交库操作。
     */
    @Deprecated
    Thread luaThread();

    /** 本端最近处理的心跳令牌，尚未处理时为 null，不随帧切换工作线程而改变。 */
    Object currentPulse();

    /**
     * 在目标库没有运行片段时执行短操作，例如发布模板、实例化或取得快照。
     * 操作期间阻止该库进入新片段，已挂起的帧保留原版本和执行位置。
     * 不得挂起或阻塞等待本执行器。其他库可继续调度。
     *
     * @param library 属于本端的代码库
     * @param operation 要执行的短操作
     * @param <T> 操作的返回类型
     * @return 操作结果。库不属于本端、任务已满、执行器关闭或操作失败时异常完成
     */
    <T> CompletionStage<T> atBoundary(LuaCodeLibrary library, Supplier<T> operation);

    /**
     * 本执行器生效的资源限制（装配期一次性设定，运行期只读）。
     *
     * <p>时间片与累计预算决定帧能被"切开"到什么粒度，是 {@link LuaFrame#kill()}
     * 与失控脚本治理的前提；源码大小等装载侧限制也读同一对象。
     *
     * @return 限制配置（不为 null）
     */
    LuaLimits limits();

    /**
     * 原子取得帧的独占执行权，在当前线程绑定该帧。并行池和串行线程遵循相同规则。
     * 校验执行器、库、Ref、值树及版本，拒绝同帧重复进入和同线程嵌套激活。
     * 其他线程可同时执行其他 Ref 的帧。
     *
     * <p>共享 env 通过当前帧的 ExecutionContext 查找具体值节点，禁止修改全局的当前值表指针。
     * 按原调用栈恢复各版本最近一层绑定，不重新调用入口或重复压栈。
     * 绑定失败只撤销本次绑定并释放执行权，不影响其他帧。
     *
     * @param frame 即将开始或恢复的帧，非 null
     * @throws IllegalStateException 当前线程已有激活帧、目标帧已被占用、归属不符或线程错误
     */
    void activate(LuaFrame frame);

    /**
     * 片段返回、移交、挂起、取消或异常时在 finally 中先解除本线程的帧及路由绑定，
     * 再释放执行权，最后才允许其他线程接手。核对帧身份，迟到调用不能清除新绑定。
     * 只在终止时释放现场和版本。普通 yield 保留根协程，VM 中断保留被打断的最深层协程。
     *
     * @param frame 刚退出片段的当前激活帧，非 null
     * @throws IllegalStateException 不是当前激活帧或线程错误
     */
    void deactivate(LuaFrame frame);

    /**
     * 所属 Minecraft 主线程每 tick 投递一次心跳，按顺序推进本端计时及主线程回传。
     * 心跳不分配帧的工作线程。挂起帧只在等待命中后恢复，关闭后忽略新心跳。
     * 读档重跑因接收额度不足而积压时，后续有空位的游戏刻继续按原序接收。
     *
     * @param pulse 本 tick 新建的心跳对象（不为 null；按引用身份比较，<b>不得复用
     *              旧令牌</b>，也不应携带允许 Lua 线程直接操作的世界对象）
     */
    void beat(Object pulse);

    /**
     * 为当前帧建立游戏刻等待。由 {@link #beat} 推进，暂停游戏期间不按墙钟推进。
     * 零刻表示在本片段退出后让出一次执行机会，不等下一刻，不在当前栈内递归恢复。
     * 取消帧时撤销等待，读档后从新调用重新计时。
     *
     * @param ticks 等待的游戏刻数
     * @return 可供异步宿主返回的完成阶段
     * @throws IllegalArgumentException ticks 为负
     * @throws IllegalStateException 没有当前帧、共享操作中请求等待或定时队列已满
     */
    CompletionStage<Void> delay(long ticks);

    /**
     * 由 LuaRef.call 提交一次调用，核对核心、库、Ref 和版本归属，拒绝重复提交。
     * 接收时固定函数、目标节点、版本图、值树和参数快照并登记请求。
     * 尚未轮到或没有空闲执行现场时处于 QUEUED，不创建协程。
     * 现场已满仍允许接收排队请求、唤醒已有现场。执行片段用尽时间片后重新排队。
     * 请求达到上限时同步拒绝新调用，不留下登记、版本持有或其他半成品。
     *
     * @param frame 待运行的帧
     * @throws IllegalArgumentException 帧归属不符
     * @throws IllegalStateException 执行器关闭、重复提交或未完成请求已达上限
     */
    void submit(LuaFrame frame);

    /**
     * 挂起并声明等待：把帧置为挂起，同时按给定键登记——任一键被投递
     * （{@link #onEvent}）时唤醒该帧并注入数据。
     *
     * <p>可一次登记<b>多个键</b>（"等事件或最多 N 毫秒"这类多源竞争由此表达）；
     * 任一源命中后，该帧的其余登记必须一并注销，否则会残留悬挂登记导致重复唤醒。
     *
     * <p>仅对已取得现场的 READY 或 RUNNING 帧登记等待。QUEUED 帧尚无现场。
     * RUNNING 帧在原子区间结束后的指令检查点让出，READY 帧可直接转为挂起。
     * 登记后、实际让出前到达的事件先保留，避免丢失唤醒。
     *
     * @param frame 本执行器已取得现场的 READY 或 RUNNING 帧
     * @param keys  等待的键（至少一个；每次请求等待使用独立的键，不能只用调用 ID）
     * @throws IllegalArgumentException keys 为空
     */
    void suspend(LuaFrame frame, String... keys);

    /**
     * 定时唤醒登记：帧与延迟登记到执行器，到点以唯一键（如 {@code __timer__17}）
     * 走 {@link #onEvent} 投递——"定时"与"事件"由此共用同一条唤醒通路。
     *
     * <p>使用单调时钟；0 表示让出后尽快恢复，不能在当前调用栈内递归续跑。
     * 计时结束只使帧就绪，不保证实时执行；帧终止或实例销毁应撤销登记。
     *
     * @param frame       待定时的帧
     * @param delayMillis 延迟毫秒数（不为负）
     */
    void schedule(LuaFrame frame, long delayMillis);

    /**
     * 按实例批量取消：终止该实例名下的全部排队与挂起帧，并注销它们的等待登记与
     * 定时任务——实例销毁（{@code LuaRuntime.destroy}）的清理入口。
     *
     * <p>调用后旧帧不得再被投递唤醒，也不得恢复执行；迟到的主线程结果或网络回包
     * 因键不再有登记而被丢弃。运行中帧按中断检查点退出并解除自己的绑定；
     * 不销毁共享模板，也不解除其他 Ref 的绑定。
     *
     * @param owner 实例引用（帧归属，见 {@link LuaFrame#ownerRef()}）；不为 null
     */
    void cancelFrames(LuaRef owner);

    /**
     * 事件投递（唯一唤醒原语）：按键找到当时已登记的等待帧，逐个注销其全部登记、
     * 把数据快照置入帧、置为就绪态等待任一空闲线程恢复。
     *
     * <p><b>语义是广播：</b>唤醒当时已登记的全部匹配帧，<b>未登记的未来等待者不补收</b>
     * （"先到事件后等待也不丢"需要业务另设有界事件队列，不能依赖本入口）。
     *
     * <p>快照必须是脱离 Lua 对象的 Java 数据：投递可能发生在 Minecraft 线程或
     * 网络线程，不得携带活的 {@code LuaTable}。
     *
     * <p>同一次等待的结果、超时和取消只有最先命中的一项生效。
     * 游戏刻等待与异步宿主超时分开计时。最后一个游戏刻定时器结束后，
     * 仍未完成的普通异步宿主请求才开始计算 30 秒超时。
     * 等待已登记但帧仍未让出时先保存事件，片段退出后才回就绪队列。
     * 完成、失败、已取消或键已过期的投递不得复活任何帧。
     *
     * @param event 事件投递（键 + 数据快照 + 序号），不为 null
     */
    void onEvent(LuaEvent event);
}

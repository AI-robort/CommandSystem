package org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor;

import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaInstance;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaRef;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaValueTable;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaFunctionRegistry;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_runtime.LuaRuntime;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_value.ValueContainer;
import org.squiddev.cobalt.LuaTable;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * 一次已接收的 Lua 调用。排队时固定调用 ID、入口、参数、版本图、目标节点和私有值树。
 * 只有取得执行现场后才创建协程。排队和挂起期间不占用工作线程。
 *
 * <p>执行现场保存根协程、当前协程、调用栈、独立中断标志和逻辑值节点栈。
 * 任一时刻最多一条线程执行该帧。时间片结束、串并行移交或等待恢复均可换线程，
 * 保留原协程、参数和中间结果。定向中断由帧本身接收，不能中断同端其他帧。
 *
 * <p>真实函数调用时入栈，返回或错误展开时出栈。挂起只解除线程绑定，不弹逻辑栈。
 * 恢复时使用原帧捕获的值节点及版本，共享 env 通过当前帧路由。
 *
 * <p>完成、失败与取消互斥。先清理等待、执行现场及版本持有，发布结果或错误，
 * 再发布终态并放行同 Ref 的下一调用。迟到的回包不得恢复终态帧。
 */
public interface LuaFrame {

    /** 运行期状态。可重跑的未完成请求随 Ref 快照保存，不保存线程或协程。 */
    enum State {
        /** 已接收，等待同一 Ref 的前序调用结束或出现空闲执行现场，尚无协程。 */
        QUEUED,
        /** 已取得现场，等待首次执行、分片续跑或唤醒后的恢复。 */
        READY,
        /** 当前片段由一条工作线程或 Lua 串行线程独占执行。 */
        RUNNING,
        /** 等待事件、定时或宿主结果，保留现场和队首位置。 */
        SUSPENDED,
        /** 正常完成。 */
        DONE,
        /** 未捕获异常或执行预算耗尽。 */
        FAILED,
        /** 主动取消或被所属 Ref、运行时终止。 */
        CANCELLED
    }

    /**
     * 原始请求的稳定标识。读档重跑沿用此标识，但每次等待仍使用新的独立等待键。
     * @return 非 null 的调用标识
     */
    UUID callId();

    /**
     * 提交时的不可变请求，调用 ID 与 {@link #callId()} 相同。切换协程或修改实参表不改变此快照。
     * 终态清理后可继续查询。使用运行期闭包的监听回调帧和内部装配帧返回 null。
     */
    LuaRef.Invocation invocation();

    /**
     * 由宿主建立的调用上下文，区别于用于值节点路由的 {@link #context()}。
     * 同帧的导入函数、嵌套协程及恢复片段沿用原调用来源。终态清理后不再持有界面引用。
     *
     * @throws IllegalStateException 帧已清理
     */
    LuaFunctionRegistry.Context caller();

    /**
     * 帧标识：生成时由 {@code util/infrastructure/MarkPool}（编号池）发号
     * （与 {@code LuaRef.id()} 同一套池管理纪律）。
     *
     * <p>标识只在所属执行器内有效。网络请求还须带会话及独立请求标识；
     * 同一帧多次等待由<b>等待键的唯一性</b>区分（见 {@link LuaEvent}），
     * 仅凭 id 不能防止复用或迟到回包误唤醒。
     *
     * @return 帧标识（不为负）
     */
    int id();

    /** 当前帧状态。 */
    State state();

    /**
     * 发起本帧调用的实例引用；非实例调用（如装配阶段的入口）可为 null。
     *
     * <p>用于把日志、等待登记与实例销毁关联到同一调用者。身份本身不构成
     * 访问其他实例的权限，权限仍由具体宿主方法判断。
     *
     * @return 调用者实例；非实例上下文返回 null
     */
    LuaRef ownerRef();

    /** 本帧所属运行环境，与账号库的归属在排队、移交和恢复时保持不变。 */
    LuaRuntime runtime();

    /** 本次调用的稳定目标 Instance；非 Ref 帧为 null。 */
    LuaInstance instance();

    /** 本次解析到的目标编译版本；非 Ref 帧为 null，创建后不随热更新改变。 */
    LuaInstance.Version version();

    /** 入口的具体值节点，非 Ref 帧为 null；创建后不随 Ref 更新改变。 */
    LuaValueTable valueTable();

    /** 逻辑栈顶值节点，尚未进入或已退出时为 null，仅在 Lua 线程读取。 */
    LuaValueTable currentValueTable();

    /**
     * 本帧逻辑节点栈的只读快照，栈顶在列表末尾。
     * 同一 Instance 的不同值节点不合并，递归同一节点也保留各层调用。
     * 挂起期间保持；每条受调度协程拥有自己的帧和栈，不能共用父帧可变栈。
     */
    List<LuaValueTable> callStack();

    /**
     * 状态树节点 → 具体编译版本的不可变快照，非 null。
     * 完整根树中每个出现位置分别列出，不按 Instance/Version 去重，
     * 多个节点允许对应同一个共享版本。旧帧保持原树及版本，业务表是活的状态。
     * 此映射不表示所有节点能同时接到共享 env，实际路由由调用栈决定。
     * 非 Ref 帧返回空映射，含 Lua 对象的映射只在 Lua 线程访问。
     */
    Map<LuaValueTable, LuaInstance.Version> bindings();

    /** 本帧独占的执行上下文，保存 env 绑定归属和路径元表缓存。 */
    ExecutionContext context();

    /** 可嵌套原子区间深度；推迟等待及普通时间片，硬预算和取消仍在 Lua 安全点生效。 */
    int atomicDepth();

    /** 最近命中的等待事件；快照已脱离投递方和 Lua 对象，未收到时为 null。 */
    LuaEvent wakeEvent();

    /** 完整返回值快照；保留数量、顺序及末尾 nil，尚未 DONE 时为空列表。 */
    List<ValueContainer> results();

    /**
     * 是否已进入 DONE、FAILED 或 CANCELLED 终态。只读取一次状态，可跨线程轮询。
     *
     * @return 已终态返回 true
     */
    boolean isDone();

    /**
     * 执行结果（状态为 DONE 时有效；否则 null）。
     *
     * <p>结果以 {@link ValueContainer 数据桥}返回：在 Lua 线程包装时已转出
     * Java 快照，因此调用方可在任意线程读取 {@code result().toJava()}，
     * 也可在 Lua 线程取回原始 Lua 形态。
     *
     * <p>此方法只取首值（无返回值与首值为 nil 都得到空容器）。
     * 完整数量、顺序与末尾 nil 通过 {@link #results()} 读取。
     *
     * @return 结果容器（DONE 时非 null；其他状态返回 null）
     */
    ValueContainer result();

    /** 失败原因（状态为 FAILED 时有效；否则 null；爆帧不外溢的护栏出口）。 */
    Throwable error();

    /** 帧内执行日志（爆帧排查用）；调用方只读取，不修改返回的日志列表。 */
    List<String> log();

    /**
     * 方法入口内部使用：真实调用开始时把目标值节点入栈，并重接所选版本 env。
     * target 须属于本帧 bindings，保存的方法入口也须携带具体值节点。
     * 同一共享版本重入其他节点时保留此前层级，全部实参按原样传递。
     *
     * @param target 本次真实调用的值节点，非 null
     * @throws IllegalArgumentException 节点不属于本帧捕获的状态树
     * @throws IllegalStateException 不是当前激活帧或线程错误
     */
    void enter(LuaValueTable target);

    /**
     * 真实返回或异常展开时弹出当前层并恢复此前路由。
     * 同版本仍有较早调用时恢复对应节点，否则解除该版本 env。
     * 不因方法读取、yield、线程迁出或 Java 暂时返回而出栈。
     * 入口须支持协程恢复、全部返回值和中间 nil；挂起不是退出。
     *
     * @throws IllegalStateException 不是当前激活帧、逻辑栈为空或线程错误
     */
    void leave();

    /** 进入原子区间，推迟普通分片及等待；硬预算和取消优先，不提供事务回滚。 */
    void beginAtomic();

    /** 结束一层原子区间；最外层退出后的指令检查点处理延期的分片或等待请求。 */
    void endAtomic();

    /** 帧拥有临时接线；Instance 不持有帧或属于某一帧的元表缓存。Lua 接线操作只在 Lua 线程访问。 */
    interface ExecutionContext {
        /** 当前是否物理激活；挂起时为 false，逻辑调用栈仍保留。 */
        boolean isActive();

        /** 本帧当前绑定到指定 Instance 的值节点；未绑定时为 null。 */
        LuaValueTable boundValue(LuaInstance instance);

        /** 节点 → 路径查找元表的只读快照；由本帧保存，不由 Instance 保存。 */
        Map<LuaValueTable, LuaTable> routes();

        /** 将栈中该 Instance 最靠上的节点接入本帧路由，核对节点和版本身份。 */
        void bind(LuaValueTable values, LuaInstance.Version version);

        /** 真实返回时解除指定版本的 env 路由，保留本片段其他节点的查找元表。 */
        void unbind(LuaInstance instance, LuaInstance.Version version);

        /** 片段退出时解除指定 Instance 的物理接线，不删除业务值或逻辑栈。 */
        void unload(LuaInstance instance);
    }

    /**
     * 阻塞等待帧完成（DONE、FAILED 或 CANCELLED）——供 Java 调用方同步取结果，
     * 免轮询 {@link #state()}。正常完成后读取结果，失败时读取错误，取消由状态区分。
     *
     * <p>只能由允许阻塞的外部线程调用；不得在任何 Lua 工作线程、Lua 串行线程或承接本帧宿主
     * 方法的 Minecraft 主线程上等待，否则可能阻塞本帧完成所必需的线程。
     * 无执行预算时本方法可能永不返回，外部调用优先使用有时限的重载。
     *
     * @throws InterruptedException 等待线程被中断
     */
    void await() throws InterruptedException;

    /**
     * 最多等待指定时长，完成返回 true，等候超时返回 false。
     *
     * <p>限制的是 Java 调用方等待的时间，不冒充脚本执行超时控制。
     * 返回 false 不改变帧状态、不取消帧；需要取消时显式调用 {@link #kill()}。
     * 阻塞线程限制与 {@link #await()} 相同。
     *
     * @param timeout 最长等待时长（不为负）
     * @param unit    时间单位
     * @return 观察到终态返回 true；等候超时返回 false
     * @throws IllegalArgumentException timeout 为负
     * @throws NullPointerException     unit 为 null
     * @throws InterruptedException     等待线程被中断
     */
    default boolean await(long timeout, TimeUnit unit) throws InterruptedException {
        Objects.requireNonNull(unit, "unit");
        if (timeout < 0) {
            throw new IllegalArgumentException("等待时长不能为负");
        }
        long timeoutNanos = unit.toNanos(timeout);
        long start = System.nanoTime();
        while (!isDone()) {
            long elapsed = System.nanoTime() - start;
            if (elapsed >= timeoutNanos) {
                return false;
            }
            TimeUnit.NANOSECONDS.sleep(Math.min(timeoutNanos - elapsed, 1_000_000L));
        }
        return true;
    }

    /**
     * 请求取消，清理后进入 CANCELLED。重复请求或调用已达终态时无副作用。
     * QUEUED、READY 和 SUSPENDED 帧直接撤销登记，运行中帧在 Lua 安全点退出。
     * 取消针对本帧，不修改共享 VM 的全局中断标志。硬预算耗尽则进入 FAILED。
     *
     * <p>不能使用强停 Java 线程来中止 Minecraft 宿主方法；已经发生的游戏副作用
     * 也不会因取消而回滚。
     *
     * <p>原子区间不能绕过硬预算或取消，仍在 Lua 安全点终止并清理。
     * Java 宿主方法返回前不强停线程；已发生的业务副作用不自动回滚。
     */
    void kill();
}

package org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor;

/**
 * LuaLimits —— 资源限制配置（装配期一次性交给执行器 / 核心）。
 *
 * <p>契约里"必须限制源码大小、设置时间片与执行预算、限制队列长度"这些要求
 * 集中在本对象上表达，避免在多个接口上散布 setter。装配完成后限制<b>不再变更</b>。
 *
 * <p>帧的累计预算跨时间片、挂起恢复和串并行移交连续计算。
 * Cobalt 的检查次数单独计数，不能直接换算成纳秒。默认工作片段为 16,000 次检查，
 * 调用累计上限为 16,384,000 次，每个受保护共享操作另限 50,000 次。
 *
 * <p><b>各限制的作用点：</b>
 * <ul>
 *   <li>{@link #sliceNanos}：单次连续执行的时间片——到点把帧挂起、回队尾，
 *       使同线程上的其他帧有机会推进（协作式调度，不是抢占）；</li>
 *   <li>{@link #budgetNanos}：单次调用帧累计执行预算，包含子函数和 Java 宿主执行时间，
 *       不计排队或挂起等待；超限在 Lua 安全点终止并清理帧，原子区间不能绕过。
 *       每次代码页顶层初始化也单独使用同一预算，失败保留旧成功版本；</li>
 *   <li>{@link #queueLimit}：全端未完成请求上限，包含排队、就绪、运行与挂起的调用。</li>
 *   <li>{@link #sourceLimitBytes}：单份源码大小上限（装载侧检查）；</li>
 *   <li>{@link #outputLimitBytes}：单帧输出量上限（脚本输出 / 日志类通道）。</li>
 *   <li>{@link #liveFrameLimit}：全端执行现场上限，挂起仍计入，尚无协程的排队请求不计入。</li>
 *   <li>{@link #workQueueLimit}：普通任务与待处理心跳的总上限；清理通知预留容量。</li>
 *   <li>{@link #valueNodeLimit}：每个 Ref 按路径展开的值节点总数上限。</li>
 *   <li>{@link #dependencyDepthLimit}：根值节点计为第一层的依赖深度上限。</li>
 * </ul>
 *
 * <p><b>取值的语义：</b>0 或负数表示<b>不限制</b>该维度（{@link #UNLIMITED}）。
 * 生产环境不应留空——无限时间片意味着一个 {@code while true do end} 就能占住
 * 整条 Lua 线程。
 *
 * @param sliceNanos       单次连续执行时间片（纳秒；&lt;= 0 不限制）
 * @param budgetNanos      单帧累计执行预算（纳秒；&lt;= 0 不限制）
 * @param queueLimit       未完成请求上限（条，&lt;= 0 不限制）
 * @param sourceLimitBytes 单份源码大小上限（字节；&lt;= 0 不限制）
 * @param outputLimitBytes 单帧输出量上限（字节；&lt;= 0 不限制）
 */
public record LuaLimits(
        long sliceNanos,
        long budgetNanos,
        int queueLimit,
        int sourceLimitBytes,
        long outputLimitBytes,
        int liveFrameLimit,
        int workQueueLimit,
        int valueNodeLimit,
        int dependencyDepthLimit) {

    /** 兼容原五参数配置；新增维度由装配方显式开启。 */
    public LuaLimits(long sliceNanos, long budgetNanos, int queueLimit, int sourceLimitBytes, long outputLimitBytes) {
        this(sliceNanos, budgetNanos, queueLimit, sourceLimitBytes, outputLimitBytes, 0, 0, 0, 0);
    }

    public LuaLimits(long sliceNanos, long budgetNanos, int queueLimit, int sourceLimitBytes,
                     long outputLimitBytes, int liveFrameLimit, int workQueueLimit, int valueNodeLimit) {
        this(sliceNanos, budgetNanos, queueLimit, sourceLimitBytes, outputLimitBytes,
                liveFrameLimit, workQueueLimit, valueNodeLimit, 0);
    }

    /** 默认：5 ms 时间片、1 s 预算、65,536 个未完成请求、1 MiB 源码/输出、1,024 个执行现场、4096 工作项、16384 值节点、256 层依赖。 */
    public static final LuaLimits DEFAULT_EXECUTION = new LuaLimits(5_000_000L, 1_000_000_000L,
            65_536, 1_048_576, 1_048_576L, 1024, 4096, 16384, 256);

    /** 全不限制（仅适合可信脚本的装配期 / 测试；承载用户脚本时应显式设值）。 */
    public static final LuaLimits UNLIMITED = new LuaLimits(0L, 0L, 0, 0, 0L);

    /** 紧凑构造器：拒绝 null 语义以外的非法组合（限值本身允许 &lt;= 0 表示不限制）。 */
    public LuaLimits {
        if (sliceNanos > 0 && budgetNanos > 0 && sliceNanos > budgetNanos) {
            throw new IllegalArgumentException(
                    "时间片不能大于累计预算: slice=" + sliceNanos + "ns, budget=" + budgetNanos + "ns");
        }
    }

    /** 是否限制了执行时间（时间片或累计预算任一有效）。 */
    public boolean limitsExecution() {
        return sliceNanos > 0 || budgetNanos > 0;
    }

    /** 是否限制了装载规模（源码大小或队列长度任一有效）。 */
    public boolean limitsLoading() {
        return sourceLimitBytes > 0 || queueLimit > 0 || liveFrameLimit > 0 || workQueueLimit > 0
                || valueNodeLimit > 0 || dependencyDepthLimit > 0;
    }
}

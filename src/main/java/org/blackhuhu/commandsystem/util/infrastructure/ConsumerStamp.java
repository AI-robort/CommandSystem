package org.blackhuhu.commandsystem.util.infrastructure;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.stamp.Stamp;

/**
 * ConsumerStamp —— 消费戳：采纳方的时间（"别人变了"）。
 *
 * <p>用在合成产物与缓存上：<b>帧引擎链戳 / 作用域合成戳 / pass 缓存戳 / 帧存戳 /
 * root 的文件戳快照</b>。它自己不产生刻度，只<b>吸收</b>别人的刻度。
 *
 * <h2>吸收规则</h2>
 * <ul>
 *   <li><b>吸收方向 = 依赖方向</b>（下游吸收上游），不写环——互吸会把上游共享戳推高，
 *       链上其他依赖者虚假重算。</li>
 *   <li><b>取 max 而非覆盖</b>：一个消费者往往聚合多个来源，
 *       设 {@code T = max(d1, d2, ...)}；逐个 {@code reset} 吸收的结果等价于
 *       直接吸收这些依赖的 max（max 的结合律），故"链式吸收"安全。</li>
 *   <li><b>接受任意戳</b>（生产 / 消费都能吸）——消费者吸收消费者是合成链常态。</li>
 *   <li><b>吸收式永不回退</b>：{@code reset} 只会让本戳变大或不变，不会变小。</li>
 * </ul>
 *
 * <h2>用法</h2>
 * <pre>
 *   if (cacheStamp.same(depStamp)) { 命中：用缓存 }
 *   else { 重算；cacheStamp.reset(dep1); cacheStamp.reset(dep2); }   // 链完 = max(各依赖戳)
 * </pre>
 *
 * <p><b>赋值语义</b>：重算成功后记的是"<b>读到的那一版</b>"（各依赖的 max），
 * 不是"算完时刻"——所以 {@link #reset(Stamp)} 接的是依赖戳，不是重新领号。
 */
public final class ConsumerStamp extends AbstractStamp {

    /**
     * 初值 <b>-1 = "还没采纳过任何版本"</b>。
     *
     * <p>为什么不是 0：真实刻度从 1 发号，而<b>生产戳的初值是 0</b>（"我从没变过"）。
     * 若消费戳也从 0 起步，一个空缓存与一个从未变更的数据源会 {@code same()} 相等——
     * 首帧被误判命中，那一次求值被永久漏掉。
     *
     * <p>-1 的结构性保证：它不是任何合法刻度，故"空缓存"与任何真实戳都不相等，
     * 首比对必然不等、首帧必算。这一条不依赖"谁先领号"，比给生产戳加出生号更干净
     * （零原子操作、也不污染生产戳的 0 语义）。
     */
    public ConsumerStamp() {
        super(-1L);
    }

    /** 便捷构造：立刻吸收一个戳（装配期常这样起手）。 */
    public ConsumerStamp(Stamp source) {
        super(-1L);
        reset(source);
    }

    /**
     * 戳同步：吸收另一个戳的刻度（取 max）。
     *
     * <p>自吸收短路——max 自身幂等，本就无操作。
     *
     * @param other 被吸收的戳（null 视为无操作）
     */
    public void reset(Stamp other) {
        if (other == null || other == this) {
            return;
        }
        advanceTo(other.value());
    }

    /**
     * 显式采纳一个刻度值（少见入口：持久化恢复 / 测试拨动）。
     *
     * <p>仍然只涨不回退——与 {@link #reset(Stamp)} 同一语义，
     * 避免出现"从外部塞一个更小的值让消费戳回退"这种破坏单调性的用法。
     */
    public void accept(long tick) {
        advanceTo(tick);
    }
}

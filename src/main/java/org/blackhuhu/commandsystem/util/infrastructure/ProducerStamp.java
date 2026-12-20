package org.blackhuhu.commandsystem.util.infrastructure;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.stamp.Stamp;

import java.util.concurrent.atomic.AtomicLong;

/**
 * ProducerStamp —— 生产戳：数据主人的时间（"我变了"）。
 *
 * <p>时钟源是<b>静态发号器</b>而非 {@code nanoTime}：每次领号必然返回不同的刻度，
 * 结构性免疫"同一刻度碰撞导致漏判"——nanoTime 精度约 100ns，连续两次写入可能落在
 * 同一刻度，会让"变了没"的比对误判命中，而漏判的后果是<b>永久停留</b>
 * （本次写入被漏、无后续写入则再也发现不了）。
 *
 * <p><b>与"全局计数器"的区别</b>：反对的是"戳的值 = 全局读数"（一处写、处处看起来变新）；
 * 本类是"<b>时钟源</b> = 全局发号器、<b>戳</b> = 私有快照"——领号即走，
 * 别处的写入不影响本戳的值。
 *
 * <p><b>用法</b>：数据被写入时调 {@link #now()}；比对恒在消费侧（{@link #same(Stamp)}）。
 */
public final class ProducerStamp extends AbstractStamp {

    /** 计时器：全局唯一，只在这里（首号 1）。 */
    private static final AtomicLong CLOCK = new AtomicLong();

    private record Snapshot(long value) implements Stamp {
        @Override public boolean same(Stamp other) { return sameValue(value, other); }
    }

    /**
     * 初值 0 = <b>"我从没变过"</b>。
     *
     * <p>消费戳的初值是 -1（"还没采纳过"），而真实刻度从 1 发号——
     * 所以"数据没写过"与"缓存没采纳过"天然不相等，首帧必算；
     * 无需让生产戳在构造时就领号（那会污染"0 = 从没变过"这个语义，还平白多一次原子自增）。
     */
    public ProducerStamp() {
        super(0L);
    }

    /** 数据写入后领新刻度。并发领号和发布的顺序可能不同，始终保留较新的刻度。 */
    public void now() { advanceTo(CLOCK.incrementAndGet()); }

    /** 领取一个新刻度并直接返回不可变戳，供创建后内容固定的数据使用。 */
    public static Stamp createSnapshot() { return new Snapshot(CLOCK.incrementAndGet()); }

    /** 固定本次读取的刻度，不领新号。后续调用 now() 不会影响已返回的戳。 */
    public Stamp snapshot() { return new Snapshot(value()); }
}

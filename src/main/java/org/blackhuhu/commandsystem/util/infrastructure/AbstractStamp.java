package org.blackhuhu.commandsystem.util.infrastructure;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.stamp.Stamp;

import java.util.concurrent.atomic.AtomicLongFieldUpdater;

/**
 * AbstractStamp —— 戳的公共数据面：一个刻度值 + 比对实现。
 *
 * <p><b>为什么要有这一层</b>：{@link ProducerStamp} 与 {@link ConsumerStamp} 的
 * 差别只在"怎么改自己的刻度"（领号 / 吸收），而"刻度怎么存、怎么比"完全相同——
 * 抽到这里，两个子类各自只加自己的方向方法。
 *
 * <p><b>字段共享而非重复</b>：两个子类若各持一份 {@code value}，
 * 在它们混着传的地方（{@code same(Stamp)}）就要靠接口方法兜底，多一次虚调用且易漏；
 * 提到基类只此一份。
 */
public abstract class AbstractStamp implements Stamp {

    // 同一更新器作用于各自的实例字段，每个戳仍只存一个 long。
    private static final AtomicLongFieldUpdater<AbstractStamp> VALUE =
            AtomicLongFieldUpdater.newUpdater(AbstractStamp.class, "value");

    /** 读操作直接取得可见快照。构造后的更新统一走 advanceTo。 */
    protected volatile long value;

    /**
     * 初值由子类显式给出——两个子类的"空"含义不同：
     * 生产戳 {@code 0}（我从没变过）、消费戳 {@code -1}（还没采纳过任何版本）。
     *
     * <p>真实刻度从 1 发号，故这两者互不相等，也就保证了"空缓存 vs 未变更数据源"
     * 首比对必然不等、首帧必算。
     */
    protected AbstractStamp(long initial) {
        this.value = initial;
    }

    /** 多个线程同时发布时保留最大刻度，晚到的旧值不能覆盖新值。 */
    final void advanceTo(long tick) {
        // 已采纳过的版本无需写入。参与更新时仍须与最新值原子地取最大值。
        if (tick > value) VALUE.accumulateAndGet(this, tick, Math::max);
    }

    @Override
    public long value() { return value; }

    /**
     * 比对：是不是同一版？
     *
     * <p>{@code null} 不设语义分支——依赖指针按装配期建好，正常路径不该出现 null；
     * 这里判为"不同版"（安全侧：宁可多算一次，不可漏算）。
     */
    @Override
    public boolean same(Stamp other) {
        return other == this || sameValue(value, other);
    }

    static boolean sameValue(long value, Stamp other) {
        return other != null && value == other.value();
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + "(" + value + ")";
    }
}

package org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.stamp;

/**
 * 当前运行期内的版本戳，供调用帧、缓存等可重建状态判断依赖是否发生变化。
 *
 * <p>生产方在数据改变时更新刻度，消费方在成功处理后采纳对应刻度。
 * 仅在同一发号器的生命周期内比对版本。持久化及跨端快照继续使用 UUID。
 */
public interface Stamp {

    /**
     * 比对：是不是同一版？
     *
     * <p>参数为任意戳（生产 / 消费皆可吸），<b>不比较大小</b>——只回答"相等吗"。
     *
     * @param other 另一个戳（null 视为不同版）
     * @return true = 同一版（消费者可命中缓存）
     */
    boolean same(Stamp other);

    /**
     * 戳数据快照：本戳当前的刻度值。
     *
     * <p>返回 long 即拷贝——无共享、可安全跨线程读。
     */
    long value();
}

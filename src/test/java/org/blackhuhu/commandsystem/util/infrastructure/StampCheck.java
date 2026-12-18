package org.blackhuhu.commandsystem.util.infrastructure;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** 多个写入者更新同一实例，检查生产戳不回退、消费戳不丢失最大值。 */
public final class StampCheck {
    private static final int WRITERS = 8;

    public static void main(String[] args) throws Exception {
        snapshots();
        var producer = new ProducerStamp();
        var consumer = new ConsumerStamp();
        check(producer.value() == 0 && consumer.value() == -1 && !consumer.same(producer), "初始刻度");
        consumer.reset(producer);
        producer.now();
        check(!consumer.same(producer), "数据变化后仍命中缓存");
        consumer.reset(new ConsumerStamp(producer));
        consumer.accept(0);
        consumer.reset(null);
        consumer.reset(consumer);
        check(consumer.same(producer) && !consumer.same(null), "吸收或比较结果错误");

        var sources = new ProducerStamp[WRITERS];
        for (int i = 0; i < sources.length; i++) {
            sources[i] = new ProducerStamp();
            sources[i].now();
        }
        var targets = new ConsumerStamp[65536];
        Arrays.setAll(targets, i -> new ConsumerStamp());
        var start = new CyclicBarrier(WRITERS);
        try (var pool = Executors.newFixedThreadPool(WRITERS)) {
            var tasks = new ArrayList<Future<Void>>();
            for (var source : sources) {
                tasks.add(pool.submit(() -> {
                    start.await();
                    long previous = producer.value();
                    for (int i = 0; i < targets.length; i++) {
                        producer.now();
                        long current = producer.value();
                        check(current > previous, "并发生产戳未向前推进");
                        previous = current;
                        check(producer.same(producer), "自身比较不一致");
                        if ((i & 1) == 0) targets[i].reset(source);
                        else targets[i].accept(source.value());
                    }
                    return null;
                }));
            }
            for (var task : tasks) task.get();
        }
        var newest = sources[WRITERS - 1];
        for (var target : targets) check(target.same(newest), "并发采纳丢失了最新版本");
        System.out.println("StampCheck OK");
    }

    private static void snapshots() {
        var producer = new ProducerStamp();
        var initial = producer.snapshot();
        check(initial.value() == 0 && producer.same(initial), "读取初始快照推进了生产戳");

        producer.now();
        var saved = producer.snapshot();
        var again = producer.snapshot();
        check(saved.same(again) && saved.same(producer) && producer.same(saved), "同一刻度比对失败");
        check(!(saved instanceof AbstractStamp) && !saved.same(null), "快照暴露了可变戳或空值比较异常");

        var independent = ProducerStamp.createSnapshot();
        check(independent.value() == saved.value() + 1 && producer.same(saved), "读取快照额外领号或影响了生产戳");
        producer.now();
        check(producer.value() == independent.value() + 1 && saved.same(again) && !saved.same(producer)
                && initial.value() == 0, "独立快照未共享发号器或历史快照随生产戳变化");
        var consumer = new ConsumerStamp(saved);
        check(consumer.same(saved) && saved.same(consumer), "消费戳未能采纳固定戳");
        consumer.reset(independent);
        check(consumer.same(independent) && !consumer.same(saved), "消费戳未能采纳新快照");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}

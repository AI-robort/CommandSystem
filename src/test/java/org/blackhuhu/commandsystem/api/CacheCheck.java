package org.blackhuhu.commandsystem.api;

import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.database.cache.CacheImpl;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** 检查同版任务共享、按对象隔离、进度和失效绑定。 */
public final class CacheCheck {
    private record Revision(long value) implements Stamp {
        @Override public boolean same(Stamp other) { return equals(other); }
    }

    private static final class Source implements Cache.KeyedSource<String> {
        final AtomicInteger loads = new AtomicInteger();
        final CountDownLatch loading = new CountDownLatch(1);
        volatile CompletableFuture<String> pending;
        volatile long version = 1;
        volatile boolean valid = true;
        String key = "controlPack:example/source";

        @Override public String key() { return key; }
        @Override public Stamp stamp() {
            if (!valid) throw new IllegalStateException("来源已失效");
            return new Revision(version);
        }

        @Override public CompletionStage<String> load(Stamp expected) {
            loads.incrementAndGet();
            var result = pending;
            loading.countDown();
            return result != null ? result : CompletableFuture.completedFuture("data" + expected.value());
        }

        // 验证内存缓存按身份区分来源。
        @Override public boolean equals(Object other) { return other instanceof Source; }
        @Override public int hashCode() { return 0; }
    }

    private static final class Recipe implements Cache.Baker<String, String> {
        final AtomicInteger calls = new AtomicInteger();
        @Override public String bake(String snapshot) {
            calls.incrementAndGet();
            return "result:" + snapshot;
        }
    }

    public static void main(String[] args) throws Exception {
        concurrent();
        progress();
        stale();
        expiredDuringBake();
        failure();
        close();
        System.out.println("CacheCheck passed");
    }

    private static void progress() throws Exception {
        try (var cache = new CacheImpl()) {
            var a = new Source();
            var b = new Source();
            b.key = "controlPack:pages:a";
            a.pending = new CompletableFuture<>();
            b.pending = new CompletableFuture<>();
            var recipe = new Recipe();
            var signal = new DirtyMarkTransfer();
            var monitor = cache.monitor();
            check(monitor.read(signal).total() == 0 && !signal.isDirty(), "监听不能触发烘焙");
            check(cache.progress("controlPack").isEmpty(), "未发起烘焙时无进度");
            var first = cache.bake(a, recipe);
            var second = cache.bake(b, recipe);
            await(a.loading);
            await(b.loading);
            var joined = new CountDownLatch(1);
            var other = cache.observed(joined::countDown).bake(a, recipe);
            await(joined);
            check(cache.progress("controlPack").orElseThrow().equals(new Bake.Progress(0, 2))
                    && cache.progress("other").isEmpty(), "不同产物按注册键计数，合并等待只算一次");
            var visible = monitor.read(signal);
            check(signal.markClean() && visible.total() == 2 && visible.completed() == 0
                    && visible.modules().equals(List.of("controlPack")), "合并等待不应重复通知实际进度");
            a.pending.complete("data1");
            get(first);
            get(other);
            check(signal.markClean() && monitor.read(null).completed() == 1, "部分完成未通知");
            get(cache.bake(a, recipe));
            check(cache.progress("controlPack").orElseThrow().equals(new Bake.Progress(1, 2)),
                    "内存命中不增加进度总量");
            check(!signal.isDirty(), "缓存命中不应置脏进度");
            b.pending.completeExceptionally(new IOException("加载失败"));
            reject(second, IOException.class);
            check(cache.progress("controlPack").isEmpty(), "最后一项失败也要结束进度");
            var end = monitor.read(null);
            check(signal.markClean() && !end.running() && end.completed() == 2 && end.cycle() == visible.cycle(),
                    "失败项也要结束本轮计数");

            var valid = new AtomicBoolean(true);
            var c = new Source();
            c.pending = new CompletableFuture<>();
            var late = cache.observed(() -> {}, valid::get).bake(c, input -> input);
            await(c.loading);
            check(cache.progress("controlPack").orElseThrow().equals(new Bake.Progress(0, 1)),
                    "下一批按需烘焙应独立计数");
            check(signal.markClean() && monitor.read(null).cycle() > end.cycle(), "新任务未开启新一轮");
            valid.set(false);
            monitor.invalidate();
            check(signal.markClean() && monitor.read(null).total() == 0, "绑定失效须撤下进度，不能显示完成");
            check(cache.progress("controlPack").isEmpty(), "绑定失效立即隐藏进度");
            c.pending.complete("late");
            reject(late, IllegalStateException.class);
            check(!signal.isDirty() && monitor.read(null).total() == 0, "旧请求恢复了失效进度");
        }
    }

    private static void expiredDuringBake() throws Exception {
        try (var cache = new CacheImpl()) {
            var valid = new AtomicBoolean(true);
            var started = new CountDownLatch(1);
            var resume = new CountDownLatch(1);
            var source = new Source();
            Cache.Baker<String, String> baker = input -> {
                started.countDown();
                await(resume);
                return input;
            };
            var previous = cache.observed(() -> {}, valid::get).bake(source, baker);
            await(started);
            var joined = new CountDownLatch(1);
            var misses = new AtomicInteger();
            var current = cache.observed(() -> {
                misses.incrementAndGet();
                joined.countDown();
            }).bake(source, baker);
            await(joined);
            valid.set(false);
            resume.countDown();
            reject(previous, IllegalStateException.class);
            check(get(current).equals("data1"), "合并等待后原绑定失效，仍可向有效调用方交付");
            check(misses.get() == 1, "失效重试不能被重复计入进度");
        }
    }

    private static void concurrent() throws Exception {
        try (var cache = new CacheImpl()) {
            var first = new Source();
            var second = new Source();
            first.pending = new CompletableFuture<>();
            var recipe = new Recipe();
            var joined = new CountDownLatch(3);
            var view = cache.observed(joined::countDown);
            var cancelled = view.bake(first, recipe);
            await(first.loading);
            var same = view.bake(first, recipe);
            var independent = view.bake(second, recipe);
            var raw = cache.read(first);
            await(joined);
            check(cancelled.toCompletableFuture().cancel(false), "单个调用可以取消等待");
            first.pending.complete("data1");
            check(get(same).equals("result:data1") && get(independent).equals("result:data1"), "烘焙结果");
            check(get(raw).equals("data1") && first.loads.get() == 1 && second.loads.get() == 1
                    && recipe.calls.get() == 2, "同一来源的同版任务合并，不同来源即使业务键一致也应隔离");
            var hits = new AtomicInteger();
            get(cache.observed(hits::incrementAndGet).bake(first, recipe));
            check(hits.get() == 0 && recipe.calls.get() == 2, "内存命中不显示进度");
            get(cache.read(second));
            check(second.loads.get() == 1, "原始快照不按 equals 合并");
        }
    }

    private static void stale() throws Exception {
        try (var cache = new CacheImpl()) {
            var source = new Source();
            var recipe = new Recipe();
            var old = source.pending = new CompletableFuture<>();
            var waiting = cache.bake(source, recipe);
            await(source.loading);
            source.pending = null;
            source.version++;
            check(get(cache.bake(source, recipe)).equals("result:data2"), "不等待过期任务");
            old.complete("data1");
            reject(waiting, IllegalStateException.class);
            check(get(cache.bake(source, recipe)).equals("result:data2") && recipe.calls.get() == 1,
                    "迟到的旧版本不能覆盖新版本");
            source.valid = false;
            reject(cache.bake(source, recipe), IllegalStateException.class);

            var guarded = new Source();
            guarded.pending = new CompletableFuture<>();
            var valid = new AtomicBoolean(true);
            var restricted = cache.observed(() -> {}, valid::get);
            var previous = restricted.read(guarded);
            await(guarded.loading);
            var current = cache.read(guarded);
            valid.set(false);
            guarded.pending.complete("active");
            reject(previous, IllegalStateException.class);
            check(get(current).equals("active"), "旧绑定失效不污染有效等待者");
            reject(restricted.read(guarded), IllegalStateException.class);
        }
    }

    private static void failure() throws Exception {
        try (var cache = new CacheImpl()) {
            var source = new Source();
            var attempts = new AtomicInteger();
            Cache.Baker<String, String> flaky = input -> {
                if (attempts.incrementAndGet() == 1) throw new IOException("模拟烘焙失败");
                return input;
            };
            reject(cache.bake(source, flaky), IOException.class);
            check(get(cache.bake(source, flaky)).equals("data1") && source.loads.get() == 1,
                    "烘焙失败后能复用原文重试");
            var recipe = new Recipe();
            get(cache.bake(source, recipe));
            check(get(cache.bake(source, recipe)).equals("result:data1") && recipe.calls.get() == 1,
                    "更换烘焙器后同版的内存成品可以复用");
        }
    }

    private static void close() throws Exception {
        var source = new Source();
        source.pending = new CompletableFuture<>();
        var cache = new CacheImpl();
        var job = cache.bake(source, new Recipe());
        await(source.loading);
        var signal = new DirtyMarkTransfer();
        check(cache.monitor().read(signal).running(), "关闭前遗漏在途任务");
        cache.close();
        cache.close();
        check(signal.isDirty() && cache.monitor().read(null).total() == 0, "关闭后残留 HUD 进度");
        check(cache.progress("controlPack").isEmpty(), "关闭后无遗留进度");
        reject(job, IllegalStateException.class);
        reject(cache.read(source), IllegalStateException.class);
        source.pending.complete("late");
    }

    private static <T> T get(CompletionStage<T> stage) throws Exception {
        return stage.toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        check(latch.await(10, TimeUnit.SECONDS), "等待后台任务超时");
    }

    private static void reject(CompletionStage<?> stage, Class<? extends Throwable> type) throws Exception {
        try {
            get(stage);
        } catch (ExecutionException failure) {
            if (type.isInstance(failure.getCause())) return;
            throw failure;
        }
        throw new AssertionError("应拒绝请求 " + type.getName());
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}

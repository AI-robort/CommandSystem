package org.blackhuhu.commandsystem.database.table;

import org.blackhuhu.commandsystem.api.database.storage.StorageLifecycle;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.Supplier;

/** 一次关闭或释放共用一个截止时间。每个存储独立决定能否交付最终快照。 */
final class StorageShutdown {
    static final int TIMEOUT_SECONDS = 5;
    private static final Executor TIMER = CompletableFuture.delayedExecutor(
            TIMEOUT_SECONDS, TimeUnit.SECONDS, Runnable::run);
    enum Result { SETTLED, TIMED_OUT }

    private final CompletableFuture<Void> gate = new CompletableFuture<>();
    private final CompletableFuture<Result> deadline = new CompletableFuture<>();

    CompletableFuture<Void> begin(List<CompletableFuture<Void>> pending) {
        var batch = CompletableFuture.allOf(pending.toArray(CompletableFuture[]::new));
        if (!batch.isDone()) TIMER.execute(() -> {
            // 到期通知独立于可能被 stop 占满的虚拟线程，表的收尾写盘也不能阻塞 JDK 公共计时器。
            if (!batch.isDone()) Thread.ofPlatform().daemon(true).name("CommandSystem-StopTimeout")
                    .start(() -> deadline.complete(Result.TIMED_OUT));
        });
        gate.complete(null);
        return batch;
    }

    CompletableFuture<Result> stop(Supplier<StorageLifecycle> target, CompletableFuture<Void> dispatched,
                                    CompletableFuture<Void> finished) {
        // 连 stop() 返回异步结果前的代码也要隔离，不能阻塞游戏主线程或其他存储的通知。
        var stopped = CompletableFuture.allOf(gate, dispatched).thenComposeAsync(unused -> {
            var storage = target.get();
            return storage == null ? CompletableFuture.completedFuture(null) : storage.stop();
        }, Thread::startVirtualThread);

        // 挂起的桥可能正依赖 stop 才能退出。期限覆盖整个节点，不修改模块自己持有的 future。
        var settled = CompletableFuture.allOf(stopped, finished).thenApply(unused -> Result.SETTLED)
                .exceptionally(failure -> {
                    // 模块也可以有自己的更短超时，它不应连带整棵树保存失败。
                    if (failure instanceof TimeoutException || failure.getCause() instanceof TimeoutException)
                        return Result.TIMED_OUT;
                    throw new CompletionException(failure);
                });
        return deadline.applyToEither(settled, Function.identity());
    }
}

package org.blackhuhu.commandsystem.database.cache;

import net.neoforged.fml.util.thread.SidedThreadGroups;
import net.neoforged.fml.loading.FMLPaths;
import org.blackhuhu.commandsystem.api.database.cache.BakeFunction;
import org.blackhuhu.commandsystem.api.database.cache.BakeService;
import org.blackhuhu.commandsystem.api.database.registry.DatabaseRegistry;
import org.blackhuhu.commandsystem.database.registry.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.database.registry.SharedChanges;
import org.blackhuhu.commandsystem.event.FileWatchEvents;
import org.blackhuhu.commandsystem.util.Side;
import org.jetbrains.annotations.ApiStatus;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** 管理器持有的本端烘焙线程。登记、检查和生成都不绑定账号。 */
@ApiStatus.Internal
public final class BakeQueue implements BakeService, AutoCloseable {
    private static final System.Logger LOG = System.getLogger(BakeQueue.class.getName());

    private final DatabaseRegistryImpl registry;
    private final ExecutorService queue;
    private final BakeFiles files;
    private volatile Thread worker;
    // 下面的归属和计数只在唯一的工作线程上读写，外部直接提交不计入正在运行的检查。
    private Origin current;
    private Set<Path> declared;

    public BakeQueue(Side side, DatabaseRegistryImpl registry) {
        this.registry = registry;
        this.files = new BakeFiles(this, () -> FileWatchEvents.watcher(side), () -> FMLPaths.CONFIGDIR.get());
        var group = switch (side) {
            case CLIENT -> SidedThreadGroups.CLIENT;
            case SERVER -> SidedThreadGroups.SERVER;
            case COMMON -> throw new IllegalArgumentException("烘焙需要具体的逻辑端");
        };
        queue = Executors.newSingleThreadExecutor(action -> {
            var thread = group.newThread(action);
            thread.setName("CommandSystem-Bake-" + side);
            thread.setDaemon(true);
            worker = thread;
            return thread;
        });
    }

    @Override public CompletionStage<Void> bake() {
        var round = new Round();
        try {
            if (queue.isShutdown()) throw new RejectedExecutionException("烘焙队列已关闭");
            var snapshot = registry.storages();
            queue.execute(() -> check(snapshot, round));
        } catch (RuntimeException failure) {
            round.result.completeExceptionally(failure);
        }
        return round.result.minimalCompletionStage();
    }

    private void check(Map<List<String>, DatabaseRegistry.Storage> storages, Round round) {
        try {
            storages.forEach((path, storage) -> storage.bakes().forEach((method, check) ->
                    checkEntry(check, new Origin(round, path, method))));
        } finally {
            round.finish();
        }
    }

    private void checkEntry(BakeFunction check, Origin origin) {
        declared = new HashSet<>();
        try {
            if (invoke(check, origin)) files.retain(origin.path, origin.method, declared);
        } finally {
            declared = null;
        }
    }

    /** 只有正在检查的本端注册入口能建立监听，不为临时函数永久保留闭包。 */
    public void watch(SharedChanges owner, Path source, Path target, BooleanSupplier valid,
                      BakeFunction generate, Path... dependencies) {
        if (Thread.currentThread() != worker || declared == null || current == null
                || registry.changes(current.path) != owner)
            throw new IllegalStateException("只能在所属存储的烘焙检查中登记依赖");
        files.watch(current.path, current.method, declared, owner, source, target, valid, generate, dependencies);
    }

    // 由公共监听服务唤醒的工作只重新检查对应方法。文件读取和业务回调均在烘焙线程。
    void recheck(List<String> path, String method) {
        if (queue.isShutdown()) return;
        var storage = registry.storages().get(path);
        var check = storage == null ? null : storage.bakes().get(method);
        if (check == null) return;
        var round = new Round();
        try {
            checkEntry(check, new Origin(round, path, method));
        } finally {
            round.finish();
        }
    }

    public void resourcesChanged() {
        var paths = registry.resourcePaths();
        if (paths.isEmpty() || queue.isShutdown()) return;
        var snapshot = registry.storages();
        for (var path : paths) registry.changes(path).markDirty();
        queue.execute(() -> {
            for (var path : paths) {
                var storage = snapshot.get(path);
                if (storage != null) storage.bakes().keySet().forEach(method -> recheck(path, method));
            }
        });
    }

    /** 多轮检查遇到同一份待生成的成品时，复用已排队的生成结果，工作线程无需阻塞等待。 */
    void follow(CompletableFuture<Void> generation) {
        var round = current.round;
        round.remaining++;
        generation.whenComplete((ignored, error) -> {
            if (error != null && round.failure == null) round.failure = error;
            var running = current;
            current = null;
            try { round.finish(); }
            finally { current = running; }
        });
    }

    @Override public void submit(BakeFunction generate) {
        Objects.requireNonNull(generate, "generate");
        Origin origin = Thread.currentThread() == worker ? current : null;
        queue.execute(() -> {
            try {
                invoke(generate, origin);
            } finally {
                if (origin != null) origin.round.finish();
            }
        });
        // 有归属的提交只能来自当前回调。入队成功后计数，回调返回后才可能出队。
        if (origin != null) origin.round.remaining++;
    }

    private boolean invoke(BakeFunction function, Origin origin) {
        current = origin;
        try {
            function.bake(this);
            return true;
        } catch (Throwable failure) {
            if (origin != null && origin.round.failure == null) origin.round.failure = failure;
            if (failure instanceof VirtualMachineError fatal) throw fatal;
            String source = origin == null ? function.getClass().getName() : origin.path + "." + origin.method;
            LOG.log(System.Logger.Level.WARNING, "烘焙失败 " + source, failure);
            return false;
        } finally {
            current = null;
        }
    }

    private record Origin(Round round, List<String> path, String method) {}

    /** 初始的一次占用对应检查本身。生成函数还可以继续提交后续函数。 */
    private static final class Round {
        final CompletableFuture<Void> result = new CompletableFuture<>();
        int remaining = 1;
        Throwable failure;

        void finish() {
            if (--remaining != 0) return;
            if (failure == null) result.complete(null);
            else result.completeExceptionally(failure);
        }
    }

    /** 关闭不取消已受理的写入。等待期间收到中断也先排空队列，最后恢复中断状态。 */
    @Override public void close() {
        if (Thread.currentThread() == worker) throw new IllegalStateException("烘焙线程不能等待自己退出");
        queue.shutdown();
        boolean interrupted = false;
        while (!queue.isTerminated()) {
            try {
                queue.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS);
            } catch (InterruptedException retry) {
                interrupted = true;
            }
        }
        files.close();
        if (interrupted) Thread.currentThread().interrupt();
    }
}

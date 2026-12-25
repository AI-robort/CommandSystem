package org.blackhuhu.commandsystem.backend.bake;

import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.fml.util.thread.SidedThreadGroups;
import org.blackhuhu.commandsystem.api.database.cache.BakeFunction;
import org.blackhuhu.commandsystem.api.database.cache.BakePort;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.backend.command.CommandResults;
import org.blackhuhu.commandsystem.database.registry.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.database.registry.SharedChanges;
import org.blackhuhu.commandsystem.event.FileWatchEvents;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;

/** 只执行已经过本端指令授权的工作。监听声明与生成均由同一工作线程管理。 */
final class BakeQueue implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(BakeQueue.class.getName());
    private final DatabaseRegistryImpl registry;
    private final BakeBackendImpl port;
    private final ExecutorService queue;
    private final BakeFiles files;
    private volatile Thread worker;
    private Origin current;
    private Set<Path> declared;

    BakeQueue(DatabaseRegistryImpl registry, BakeBackendImpl port) {
        this.registry = registry;
        this.port = port;
        var side = registry.side();
        files = new BakeFiles(this, side, () -> FileWatchEvents.watcher(side), () -> FMLPaths.CONFIGDIR.get());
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

    private static DataObject empty() { return new org.blackhuhu.commandsystem.util.data_object.DataObject(); }

    /** 一轮包含检查本身、检查提交的工作和后续嵌套提交。各项失败互不阻断。 */
    CompletionStage<DataObject> check(Set<String> requests, List<List<String>> paths) {
        var round = new Round();
        var snapshot = registry.storages();
        queue.execute(() -> {
            try {
                boolean scan = requests.contains("*");
                var missing = new HashSet<>(requests);
                // 存储名和方法名优先。只有剩余的文件路径需要解析各存储的文件描述。
                var filenames = new HashSet<>(requests);
                if (!scan) snapshot.forEach((path, storage) -> {
                    String name = String.join("/", path);
                    filenames.remove(name);
                    for (String method : storage.bakes().keySet()) filenames.remove(name + "#" + method);
                });
                for (var entry : snapshot.entrySet()) {
                    var path = entry.getKey();
                    if (paths != null && !paths.contains(path)) continue;
                    String storage = String.join("/", path);
                    for (var method : entry.getValue().bakes().entrySet()) {
                        var origin = new Origin(round, path, method.getKey());
                        try {
                            if (!scan) {
                                String name = storage + "#" + method.getKey();
                                boolean matched = requests.contains(storage) || requests.contains(name);
                                if (matched) {
                                    missing.remove(storage);
                                    missing.remove(name);
                                }
                                for (String file : filenames) {
                                    if (files.matches(path, method.getKey(), file, method.getValue())) {
                                        matched = true;
                                        missing.remove(file);
                                    }
                                }
                                if (!matched) continue;
                            }
                            checkEntry(method.getValue(), origin);
                        } catch (RuntimeException | Error failure) {
                            if (failure instanceof VirtualMachineError fatal) throw fatal;
                            round.fail(failure);
                        }
                    }
                }
                if (!scan && !missing.isEmpty() && round.failure.get() == null)
                    round.answer = CommandResults.error("UNKNOWN_BAKE");
            } finally {
                round.finish();
            }
        });
        return round.result.minimalCompletionStage();
    }

    private void checkEntry(BakeFunction check, Origin origin) {
        var previous = current;
        current = origin;
        declared = new HashSet<>();
        try {
            var target = check.getTarget();
            if (target.isPresent()) {
                files.watch(origin.path, origin.method, declared, registry.changes(origin.path),
                        check.getSources(), target.get(), check::isValid, check);
            } else check.bake(port);
            files.retain(origin.path, origin.method, declared);
        } catch (RuntimeException | Error failure) {
            if (failure instanceof VirtualMachineError fatal) throw fatal;
            origin.round.fail(failure);
            LOG.log(System.Logger.Level.WARNING, "烘焙检查失败 " + origin.path + "." + origin.method, failure);
        } finally {
            declared = null;
            current = previous;
        }
    }

    void watch(SharedChanges owner, Path source, Path target, BooleanSupplier valid,
               BakeFunction generate, Path... dependencies) {
        if (Thread.currentThread() != worker || declared == null || current == null
                || registry.changes(current.path) != owner)
            throw new IllegalStateException("只能在所属存储的烘焙检查中登记依赖");
        var sources = new ArrayList<Path>();
        sources.add(source);
        sources.addAll(List.of(dependencies));
        files.watch(current.path, current.method, declared, owner, sources, target, valid, generate);
    }

    // 监听线程只通过同一指令投递通知，内容确认和局部重查都在本端队列内。
    void signal(BakeFunction notification) { port.submit(notification); }

    void recheck(List<String> path, String method) {
        var storage = registry.storages().get(path);
        var check = storage == null ? null : storage.bakes().get(method);
        if (check == null) return;
        var round = new Round();
        try { checkEntry(check, new Origin(round, path, method)); }
        finally { round.finish(); }
    }

    boolean onWorker() { return Thread.currentThread() == worker; }

    Origin origin() { return onWorker() ? current : null; }

    void follow(CompletionStage<?> generation) { current.round.follow(generation); }

    CompletionStage<DataObject> readBaked(Path product, BakeFunction generate, DataFileReader.Reader read,
                                          DirtyMarkTransfer dirty) {
        // 先在本端线程检查。等待指令和生成期间交还线程，其他桥可加入同一次生成。
        return CompletableFuture.supplyAsync(() -> files.readBaked(product, generate, read, dirty, port, queue), queue)
                .thenCompose(Function.identity()).minimalCompletionStage();
    }

    /** 已经由检查指令核验过的生成动作。无需为内部写盘再次进入检查。 */
    void generate(BakeFunction action) {
        var origin = current;
        var task = run(origin, () -> { action.bake(port); return empty(); });
        if (origin != null) origin.round.follow(task);
    }

    CompletionStage<DataObject> submit(Origin origin, BakeRequest file, BakeFunction generate) {
        return run(origin, () -> {
            files.submit(file, generate, port);
            return empty();
        });
    }

    CompletionStage<DataObject> submitAsync(Origin origin, BakeRequest file, Function<BakePort, DataObject> generate) {
        return run(origin, () -> file == null ? generate.apply(port) : files.submitAsync(file, generate, port));
    }

    private CompletionStage<DataObject> run(Origin origin, Supplier<DataObject> task) {
        return CompletableFuture.supplyAsync(() -> {
            current = origin;
            try {
                return Objects.requireNonNull(task.get(), "烘焙函数返回 null");
            } finally {
                current = null;
            }
        }, queue).minimalCompletionStage();
    }

    record Origin(Round round, List<String> path, String method) {}

    static final class Round {
        private final CompletableFuture<DataObject> result = new CompletableFuture<>();
        private final AtomicInteger remaining = new AtomicInteger(1);
        private final AtomicReference<Throwable> failure = new AtomicReference<>();
        private DataObject answer = empty();

        void fail(Throwable cause) { failure.compareAndSet(null, cause); }

        void follow(CompletionStage<?> stage) {
            remaining.incrementAndGet();
            stage.whenComplete((ignored, error) -> {
                if (error != null) fail(error);
                finish();
            });
        }

        void finish() {
            if (remaining.decrementAndGet() != 0) return;
            if (failure.get() == null) result.complete(answer);
            else result.completeExceptionally(failure.get());
        }
    }

    void checkStop() {
        if (Thread.currentThread() == worker) throw new IllegalStateException("烘焙线程不能等待自己退出");
    }

    @Override public void close() {
        checkStop();
        queue.shutdown();
        boolean interrupted = false;
        while (!queue.isTerminated()) {
            try { queue.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS); }
            catch (InterruptedException retry) { interrupted = true; }
        }
        files.close();
        if (interrupted) Thread.currentThread().interrupt();
    }
}

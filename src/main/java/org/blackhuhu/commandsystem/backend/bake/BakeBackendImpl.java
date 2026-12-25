package org.blackhuhu.commandsystem.backend.bake;

import net.minecraft.util.thread.BlockableEventLoop;
import org.blackhuhu.commandsystem.api.backend.CommandFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation.RegisterCommand;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation.RegisterCommand.Caller;
import org.blackhuhu.commandsystem.api.database.cache.BakeBackend;
import org.blackhuhu.commandsystem.api.database.cache.BakeFunction;
import org.blackhuhu.commandsystem.api.database.cache.BakePort;
import org.blackhuhu.commandsystem.api.database.cache.BakeService;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation.RegisterBackend;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.backend.command.CommandDispatcher;
import org.blackhuhu.commandsystem.backend.command.CommandScope;
import org.blackhuhu.commandsystem.database.registry.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.database.registry.SharedChanges;
import org.blackhuhu.commandsystem.util.Side;
import org.jetbrains.annotations.ApiStatus;

import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.blackhuhu.commandsystem.backend.command.CommandResults.error;
import static org.blackhuhu.commandsystem.backend.command.CommandResults.reject;

/** 每端一个后端。函数只保留至指令认领，命令文本和网络数据里都没有 Java 函数。 */
@ApiStatus.Internal
@Version("1.0")
@RegisterBackend(key = BakeBackend.KEY, side = Side.COMMON)
public final class BakeBackendImpl implements BakeBackend, BakeService, AutoCloseable {
    private static final System.Logger LOG = System.getLogger(BakeBackendImpl.class.getName());
    private record Submission(BakeRequest file, Supplier<CompletionStage<DataObject>> execute) {}
    private final Map<UUID, Submission> pending = new ConcurrentHashMap<>();
    private final Map<BakeRequest, CompletableFuture<DataObject>> active = new ConcurrentHashMap<>();
    private CommandDispatcher dispatcher;
    private BakeQueue queue;
    private final CompletableFuture<Void> drained = new CompletableFuture<>();
    private Executor main;
    private int accepted;
    private boolean closed;

    public void bind(DatabaseRegistryImpl database, CommandDispatcher dispatcher, Executor main) {
        if (queue != null || closed) throw new IllegalStateException("烘焙后端已装配或已关闭");
        this.dispatcher = dispatcher;
        this.main = main;
        queue = new BakeQueue(database, this);
    }

    @Override public void init(DataObject data) {}
    @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
    @Override public boolean release(String key) { return false; }
    @Override public void saveOnRelease() {}

    /** 无参指令只在本端执行一轮完整扫描。 */
    @RegisterCommand(template = KEY, side = Side.CLIENT, caller = Caller.SYSTEM)
    private CompletionStage<DataObject> scanClient(DataObject input) { return check(Set.of("*")); }

    @RegisterCommand(template = KEY, side = Side.SERVER, caller = Caller.SYSTEM)
    private CompletionStage<DataObject> scanServer(DataObject input) { return check(Set.of("*")); }

    private CompletionStage<DataObject> check(Set<String> requests) {
        acquire();
        try {
            return queue.check(requests, null).whenComplete((result, error) -> finish());
        } catch (RuntimeException failure) {
            finish();
            throw failure;
        }
    }

    @Override
    @RegisterCommand(template = COMMAND_TEMPLATE, side = Side.CLIENT, caller = Caller.SYSTEM)
    public CompletionStage<DataObject> function(CommandFrame frame, DataObject input) {
        if (!(frame.getIdentity() instanceof CallIdentity.SystemIdentity)) return reject("FORBIDDEN");
        try {
            var descriptor = input.get("file").orElseThrow().toJava(DataObject.class);
            if (descriptor.get("ticket").isPresent()) {
                var file = BakeRequest.read(descriptor, true);
                var id = UUID.fromString(BakeRequest.text(descriptor, "ticket"));
                var submitted = pending.remove(id);
                if (submitted == null || !submitted.file.equals(file)) return reject("FORBIDDEN");
                return submitted.execute.get();
            }
            return prepare(BakeRequest.targets(descriptor));
        } catch (IllegalArgumentException | NoSuchElementException | ClassCastException invalid) {
            return reject("INVALID_ARGUMENT");
        } catch (RejectedExecutionException stopped) {
            return reject("UNAVAILABLE");
        }
    }

    /** 定向指令只匹配本端已登记的烘焙函数及其依赖。文件传输由数据桥独立完成。 */
    private CompletionStage<DataObject> prepare(List<BakeRequest> files) {
        var targets = new LinkedHashSet<String>();
        for (var file : files) targets.add(file.request());
        return check(targets).exceptionally(failure -> error("BAKE_FAILED"));
    }

    @RegisterCommand(template = COMMAND_TEMPLATE, side = Side.SERVER, caller = Caller.SYSTEM)
    private CompletionStage<DataObject> server(CommandFrame frame, DataObject input) {
        return function(frame, input);
    }

    /** 由同一条指令在主线程认领本端函数；失败、拒收和关闭时不保留提交者的闭包。 */
    private CompletionStage<DataObject> dispatch(BakeRequest file, Supplier<CompletionStage<DataObject>> execute) {
        var id = UUID.randomUUID();
        var submission = new Submission(file, execute);
        acquire();
        pending.put(id, submission);
        try {
            return CommandScope.systemCommand(dispatcher, file.command(id)).whenComplete((answer, failure) -> {
                boolean unclaimed = pending.remove(id, submission);
                finish();
                if (unclaimed && failure == null) {
                    var code = answer.get("errorCode").map(v -> v.toJava(String.class)).orElse("UNAVAILABLE");
                    throw new RejectedExecutionException("未受理烘焙指令 " + code);
                }
            });
        } catch (RuntimeException error) {
            pending.remove(id);
            finish();
            throw error;
        }
    }

    @Override public CompletionStage<Void> bake() {
        try {
            return CommandScope.systemCommand(dispatcher, KEY).thenApply(reply -> {
                if (reply.get("errorCode").isPresent()) throw new RejectedExecutionException("未受理本端烘焙扫描");
                return null;
            });
        } catch (RuntimeException rejected) {
            return CompletableFuture.failedStage(rejected);
        }
    }

    public void resourcesChanged(List<List<String>> paths) {
        dispatch(BakeRequest.RESOURCES, () -> queue.check(Set.of("*"), paths));
    }

    /** 持有本端生命周期直到每个等待者各自读完成品。普通数据桥不会进入这里。 */
    public CompletionStage<DataObject> readBaked(Path product, BakeFunction generate, DataFileReader.Reader read,
                                                DirtyMarkTransfer dirty) {
        if (product == null || generate == null || read == null) return reject("INVALID_ARGUMENT");
        try {
            acquire();
        } catch (RejectedExecutionException stopped) {
            return reject("UNAVAILABLE");
        }
        try {
            return queue.readBaked(product, generate, read, dirty).whenComplete((value, failure) -> finish());
        } catch (RuntimeException failure) {
            finish();
            throw failure;
        }
    }

    /** 缺省生成沿用一次性本端指令，只有队列检查过的成品路径可以到达这里。 */
    CompletionStage<DataObject> generateProduct(String relative, BakeFunction action) {
        if (!queue.onWorker()) throw new IllegalStateException("必须先检查本端成品");
        return dispatch(new BakeRequest(relative, null), () -> queue.submit(null, null, action));
    }

    public void watch(SharedChanges owner, Path source, Path product, BooleanSupplier valid,
                      BakeFunction generate, Path... dependencies) {
        queue.watch(owner, source, product, valid, generate, dependencies);
    }

    @Override public void submit(BakeFunction generate) {
        submitLocal(null, generate);
    }

    @Override public void submit(DataObject file, BakeFunction generate) {
        submitLocal(BakeRequest.read(file, false), generate);
    }

    private void submitLocal(BakeRequest file, BakeFunction generate) {
        Objects.requireNonNull(generate, "generate");
        var origin = queue.origin();
        var stage = dispatch(file == null ? BakeRequest.DIRECT : file, () -> queue.submit(origin, file, generate));
        if (origin != null) origin.round().follow(stage);
        else stage.whenComplete((ignored, failure) -> {
            if (failure != null) LOG.log(System.Logger.Level.WARNING, "烘焙提交失败", failure);
        });
    }

    @Override public CompletionStage<DataObject> submitAsync(Function<BakePort, DataObject> generate) {
        return async(null, generate);
    }

    @Override public CompletionStage<DataObject> submitAsync(DataObject file, Function<BakePort, DataObject> generate) {
        try { return async(BakeRequest.read(file, false), generate); }
        catch (RuntimeException invalid) { return CompletableFuture.failedStage(invalid); }
    }

    private CompletionStage<DataObject> async(BakeRequest file, Function<BakePort, DataObject> generate) {
        try {
            Objects.requireNonNull(generate, "generate");
            var origin = queue.origin();
            var result = dispatch(file == null ? BakeRequest.DIRECT : file,
                    () -> file == null ? queue.submitAsync(origin, null, generate) : shared(origin, file, generate));
            if (origin != null) origin.round().follow(result);
            return result;
        } catch (RuntimeException rejected) {
            return CompletableFuture.failedStage(rejected);
        }
    }

    private CompletionStage<DataObject> shared(BakeQueue.Origin origin, BakeRequest file,
                                               Function<BakePort, DataObject> generate) {
        var next = new CompletableFuture<DataObject>();
        var pendingWrite = active.putIfAbsent(file, next);
        if (pendingWrite != null) return pendingWrite.thenApply(DataObject::copy);
        try {
            queue.submitAsync(origin, file, generate).whenComplete((value, error) -> {
                active.remove(file, next);
                if (error != null) next.completeExceptionally(error);
                else next.complete(value);
            });
        } catch (RuntimeException rejected) {
            active.remove(file, next);
            next.completeExceptionally(rejected);
        }
        return next.thenApply(DataObject::copy);
    }

    // 覆盖从提交到主线程派发之间的窗口。关闭时仍允许已受理的生成函数向队尾提交子工作。
    private synchronized void acquire() {
        if (closed && !(queue.onWorker() && accepted > 0))
            throw new RejectedExecutionException("烘焙后端已关闭");
        accepted++;
    }

    private synchronized void finish() {
        if (--accepted == 0 && closed) drained.complete(null);
    }

    public void checkStop() { queue.checkStop(); }

    @Override public void close() {
        checkStop();
        synchronized (this) {
            closed = true;
            if (accepted == 0) drained.complete(null);
        }
        // 指令入场和完成回调都要经过本端主线程，关闭时继续处理已投递的工作。
        if (main instanceof BlockableEventLoop<?> loop && loop.isSameThread()) loop.managedBlock(drained::isDone);
        else drained.join();
        queue.close();
    }
}

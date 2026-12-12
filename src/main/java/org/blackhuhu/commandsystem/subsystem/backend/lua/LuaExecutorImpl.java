package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.blackhuhu.commandsystem.api.backend.lua.LuaExecutor;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaCodeLibrary;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaRef;
import org.blackhuhu.commandsystem.subsystem.database.lua_code_library.LuaCodeLibraryImpl;
import org.blackhuhu.commandsystem.subsystem.database.lua_code_library.LuaRefImpl;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * 每个逻辑端一个工作池和一条串行队列。同一 Ref 只调度队首，挂起时保留位置。
 * 调度锁仅保护队列和等待状态。捕获、执行、清理和交付结果都在锁外进行。
 */
public final class LuaExecutorImpl implements LuaExecutor, AutoCloseable {
    // 请求上限约束已接收的总量。只有获得现场名额后才会创建协程，挂起期间仍占名额。
    private static final int MAX_REQUESTS = 65_536;
    private static final int MAX_CONTEXTS = 1024;
    // 服务端为其他账号留下现场，即使一个账号的全部协程都在长期等待。客户端只有一个库。
    static final int MAX_ACCOUNT_CONTEXTS = MAX_CONTEXTS - 32;
    private static final int MAX_TASKS = 4096;
    private static final int WORKERS = Math.clamp(Runtime.getRuntime().availableProcessors() - 1, 2, 8);

    private final LuaKernelImpl kernel;
    private final Object lock = new Object();
    private final Object identity = new Object();
    private final ThreadLocal<Job> current = new ThreadLocal<>();
    private final ThreadLocal<Boolean> schedulerThread = new ThreadLocal<>();
    private final ExecutorService workers = Executors.newFixedThreadPool(WORKERS, threads("worker"));
    private final ScheduledThreadPoolExecutor serial = new ScheduledThreadPoolExecutor(1, threads("serial"));
    private final Map<Frame, Job> live = new IdentityHashMap<>();
    // 保持 FIFO，同时让批量取消或关服时移除任意排队项不必扫描整条队列。
    private final Map<LuaRef, LinkedHashSet<Job>> queues = new IdentityHashMap<>();
    private final RoundRobin waiting = new RoundRobin();
    private final RoundRobin continuations = new RoundRobin();
    private final Map<LuaCodeLibraryImpl, Integer> contextsByLibrary = new IdentityHashMap<>();
    private final LinkedHashSet<LuaCodeLibraryImpl> replayBacklog = new LinkedHashSet<>();
    private int contexts;
    private int workersInUse;
    private boolean preferResume = true;
    private final PriorityQueue<Delay> timers = new PriorityQueue<>(Comparator.comparingLong(Delay::due));
    private long ticks;
    private int admitting;
    private int boundaries;
    private volatile boolean closed;

    LuaExecutorImpl(LuaKernelImpl kernel) {
        this.kernel = kernel;
        serial.setRemoveOnCancelPolicy(true);
    }

    /** 只在接收之前报告容量不足。由存档恢复的请求保留在原库，下一次有容量时重试。 */
    public static final class QueueFullException extends IllegalStateException {
        private QueueFullException() { super("Lua 未完成请求已达 " + MAX_REQUESTS + " 条，请稍后重试"); }
    }

    public void deferReplay(LuaCodeLibraryImpl library) {
        synchronized (lock) {
            if (!closed) replayBacklog.add(library);
        }
    }

    private ThreadFactory threads(String role) {
        var factory = Thread.ofPlatform().daemon(true).inheritInheritableThreadLocals(false)
                .name("commandsystem-lua-" + role + "-", 1).factory();
        return task -> factory.newThread(() -> {
            schedulerThread.set(true);
            try {
                task.run();
            } finally {
                schedulerThread.remove();
            }
        });
    }

    /** 对外只留下请求、状态和结果。即使业务方一直保留帧，也不保留执行器、版本图或账号。 */
    private static final class Frame implements LuaRef.Frame {
        final Object identity;
        final LuaRef.Invocation invocation;
        final CompletableFuture<List<DataValue>> result = new CompletableFuture<>();
        final CompletionStage<List<DataValue>> view = result.minimalCompletionStage();
        volatile LuaRef.ValueNode target;
        volatile State state = State.QUEUED;

        Frame(Object identity, LuaRef.ValueNode target, LuaRef.Invocation invocation) {
            this.identity = identity;
            this.target = target;
            this.invocation = invocation;
        }

        @Override public LuaRef.Invocation invocation() { return invocation; }
        @Override public CompletionStage<List<DataValue>> results() { return view; }

        @Override
        public LuaRef.ValueNode target() {
            LuaRef.ValueNode node = target;
            if (node == null) throw new IllegalStateException("调用帧已清理");
            return node;
        }
    }

    // 只放各 Ref 的队首。账号由独立代码库标识，不能用不同账号间可能相同的 refKey。
    private static final class RoundRobin {
        private final LinkedHashMap<LuaCodeLibraryImpl, LinkedHashSet<Job>> accounts = new LinkedHashMap<>();

        void add(Job job) {
            accounts.computeIfAbsent(job.owner.library(), ignored -> new LinkedHashSet<>()).add(job);
        }

        void remove(Job job) {
            var library = job.owner.library();
            var jobs = accounts.get(library);
            if (jobs != null && jobs.remove(job) && jobs.isEmpty()) accounts.remove(library);
        }

        boolean isEmpty() { return accounts.isEmpty(); }

        Job take(Predicate<LuaCodeLibraryImpl> eligible) {
            var iterator = accounts.entrySet().iterator();
            while (iterator.hasNext()) {
                var entry = iterator.next();
                var library = entry.getKey();
                if (!eligible.test(library)) continue;
                var jobs = entry.getValue();
                iterator.remove();
                Job next = jobs.removeFirst();
                if (!jobs.isEmpty()) accounts.put(library, jobs);
                return next;
            }
            return null;
        }
    }

    private boolean canStart(LuaCodeLibraryImpl library) {
        return kernel.side() != Side.SERVER || contextsByLibrary.getOrDefault(library, 0) < MAX_ACCOUNT_CONTEXTS;
    }

    /** 仅在调度锁内分配名额，首次运行与恢复轮流取用工作线程。现场已满时仍能恢复。 */
    private void dispatch() {
        while (!closed && workersInUse < WORKERS) {
            Job start = contexts < MAX_CONTEXTS && (!preferResume || continuations.isEmpty())
                    ? waiting.take(this::canStart) : null;
            Job job = start != null ? start : continuations.take(ignored -> true);
            if (job == null) return;
            preferResume = start != null;
            if (start != null) {
                contexts++;
                contextsByLibrary.merge(job.owner.library(), 1, Integer::sum);
                job.admitted = true;
            }
            workersInUse++;
            job.scheduled = true;
            job.frame.state = State.READY;
            workers.execute(() -> runSlice(job, true));
        }
    }

    private final class Job {
        final Frame frame;
        final LuaRefImpl owner;
        LuaExecution.Capture binding;
        LuaExecution execution;
        final List<Delay> delays = new ArrayList<>();
        CompletableFuture<Void> yield;
        Wait wait;
        volatile boolean cancelled;
        boolean scheduled;
        boolean admitted;
        boolean finishing;
        boolean onSerial;

        Job(Frame frame, LuaRefImpl owner, LuaExecution.Capture binding) {
            this.frame = frame;
            this.owner = owner;
            this.binding = binding;
        }

        /** 同一个任务从入队到当前时间片结算一直占有调度权，回包和取消不会重复提交。 */
        void enqueue() {
            if (scheduled || finishing || cancelled) return;
            if (admitted) frame.state = State.READY;
            if (onSerial) {
                scheduled = true;
                serial.execute(() -> runSlice(this, false));
            } else {
                (admitted ? continuations : waiting).add(this);
                dispatch();
            }
        }

        boolean cancel() {
            if (finishing || cancelled) return false;
            cancelled = true;
            if (wait != null) wait.disarm();
            // 非队首也能独立清理，不能被前一帧的长等待拦住。
            if (!scheduled) {
                (admitted ? continuations : waiting).remove(this);
                scheduled = true;
                workers.execute(() -> runSlice(this, false));
            }
            return true;
        }
    }

    @Override
    public LuaRef.Frame submit(LuaRef.ValueNode target, LuaRef.Invocation invocation) {
        Objects.requireNonNull(invocation);
        synchronized (lock) {
            if (closed) throw new IllegalStateException("Lua 执行器已关闭");
            if (live.size() + admitting >= MAX_REQUESTS) throw new QueueFullException();
            admitting++;
        }

        LuaExecution.Capture binding = null;
        boolean accepted = false;
        try {
            binding = kernel.capture(target, invocation);
            var owner = binding.owner();
            var frame = new Frame(identity, target, invocation);
            var job = new Job(frame, owner, binding);
            synchronized (lock) {
                if (closed) throw new IllegalStateException("Lua 执行器已关闭");
                var queue = queues.computeIfAbsent(owner, ignored -> new LinkedHashSet<>());
                queue.add(job);
                live.put(frame, job);
                if (queue.getFirst() == job) job.enqueue();
                accepted = true; // 从此由调度器统一清理
                releaseAdmission();
            }
            return frame;
        } finally {
            if (!accepted) {
                try {
                    if (binding != null) binding.owner().finish(invocation);
                } finally {
                    synchronized (lock) {
                        releaseAdmission();
                    }
                }
            }
        }
    }

    private void releaseAdmission() {
        if (--admitting == 0) lock.notifyAll();
    }

    private void runSlice(Job job, boolean workerSlot) {
        List<DataValue> result = null;
        Throwable failure = null;
        if (!job.cancelled) {
            job.frame.state = State.RUNNING;
            current.set(job);
            try {
                if (job.execution == null) {
                    job.execution = new LuaExecution(kernel, job.binding, job.owner, job.frame.target, job.frame.invocation);
                    job.binding = null;
                }
                result = job.execution.step();
                if (result == null) job.onSerial = job.execution.serial();
                else result = List.copyOf(result);
            } catch (Throwable error) {
                failure = error;
            } finally {
                current.remove();
            }
        }

        CompletableFuture<Void> yield;
        boolean terminal;
        synchronized (lock) {
            if (workerSlot) workersInUse--;
            job.scheduled = false;
            yield = job.yield;
            job.yield = null;
            terminal = job.cancelled || result != null || failure != null;
            if (terminal) {
                job.finishing = true;
                if (job.wait != null) job.wait.disarm();
                job.wait = null;
                for (var delay : job.delays) timers.remove(delay);
            } else if (job.wait != null && !job.wait.ready) {
                job.frame.state = State.SUSPENDED;
            } else {
                job.enqueue();
            }
            dispatch();
        }

        // delay(0) 只有在当前片段退出之后才完成，不能在宿主方法栈内递归恢复。
        if (yield != null) {
            if (terminal) yield.cancel(false);
            else yield.complete(null);
        }
        if (!terminal) return;
        for (var delay : job.delays) delay.future.cancel(false);
        try {
            // 排队时取消、首次构造失败和正常结束都需要撤销同一份登记。
            job.owner.finish(job.frame.invocation);
        } catch (Throwable error) {
            if (failure == null) failure = error;
        } finally {
            // 完成回调可能继续占用此任务，先解除它对协程和旧版闭包的最后一处持有。
            job.execution = null;
            job.binding = null;
        }
        var frame = job.frame;
        frame.target = null;
        frame.state = job.cancelled ? State.CANCELLED : failure != null ? State.FAILED : State.DONE;
        synchronized (lock) {
            live.remove(frame);
            if (job.admitted) {
                contexts--;
                contextsByLibrary.compute(job.owner.library(), (library, count) -> count == 1 ? null : count - 1);
            }
            dispatch();
        }

        try {
            if (job.cancelled) frame.result.cancel(false);
            else if (failure != null) frame.result.completeExceptionally(diagnostic(failure));
            else frame.result.complete(result);
        } finally {
            synchronized (lock) {
                var queue = queues.get(job.owner);
                boolean first = queue.getFirst() == job;
                queue.remove(job);
                if (queue.isEmpty()) queues.remove(job.owner);
                else if (first) queue.getFirst().enqueue();
            }
        }
    }

    /** LuaError 及其原因可能间接持有整张 Lua 表。仅交付可独立保留的诊断。 */
    private static Throwable diagnostic(Throwable failure) {
        var error = new IllegalStateException(failure.getClass().getSimpleName() + ": " + LuaValues.diagnostic(failure));
        error.setStackTrace(failure.getStackTrace());
        return error;
    }

    private Frame owned(LuaRef.Frame frame) {
        if (!(frame instanceof Frame accepted) || accepted.identity != identity) {
            throw new IllegalArgumentException("调用帧不属于本执行器");
        }
        return accepted;
    }

    @Override public State state(LuaRef.Frame frame) { return owned(frame).state; }
    @Override public Optional<LuaRef.Frame> currentFrame() { return Optional.ofNullable(current.get()).map(j -> j.frame); }
    @Override public Optional<LuaRef.ValueNode> currentNode() { return Optional.ofNullable(current.get()).map(j -> j.execution.node()); }

    boolean cancellationRequested() {
        Job job = current.get();
        return job != null && job.cancelled;
    }

    private Job running() {
        Job job = current.get();
        if (job == null) throw new IllegalStateException("当前线程没有正在执行的 Lua 帧");
        if (job.cancelled) throw new CancellationException();
        return job;
    }

    @Override
    public <T> CompletionStage<T> atBoundary(LuaCodeLibrary library, Supplier<T> operation) {
        Objects.requireNonNull(operation);
        var result = new CompletableFuture<T>();
        synchronized (lock) {
            if (closed || boundaries >= MAX_TASKS) {
                return CompletableFuture.failedFuture(new IllegalStateException("Lua 执行器已关闭或边界任务已满"));
            }
            boundaries++;
            workers.execute(() -> {
                try {
                    if (closed) throw new CancellationException();
                    if (!(library instanceof LuaCodeLibraryImpl local) || local.kernel() != kernel) {
                        throw new IllegalArgumentException("代码库不属于本执行器");
                    }
                    result.complete(local.boundary(operation));
                } catch (Throwable error) {
                    result.completeExceptionally(error);
                } finally {
                    synchronized (lock) {
                        boundaries--;
                    }
                }
            });
        }
        return result.minimalCompletionStage();
    }

    /** 每次挂起都有独立的等待对象。即使沿用同一调用标识，旧回包也无法唤醒下一次等待。 */
    private final class Wait {
        final Job job;
        ScheduledFuture<?> timeout;
        List<DataValue> values;
        Throwable failure;
        boolean ready;

        Wait(Job job) {
            this.job = job;
        }

        void arm() {
            // 游戏延迟只按 tick 计时。最后一个定时器触发后，仍未结束的宿主请求再受超时保护。
            if (!ready && !job.cancelled && job.delays.isEmpty() && timeout == null) {
                timeout = serial.schedule(() -> receive(null, new TimeoutException("Lua 宿主方法等待超时")),
                        30, TimeUnit.SECONDS);
            }
        }

        void disarm() {
            if (timeout != null) timeout.cancel(false);
        }

        void receive(List<DataValue> data, Throwable error) {
            synchronized (lock) {
                if (job.wait != this || ready || job.cancelled) return;
                ready = true;
                values = data;
                failure = error;
                disarm();
                if (job.frame.state == State.SUSPENDED) job.enqueue();
            }
        }
    }

    void suspend(CompletionStage<List<DataValue>> stage) {
        Objects.requireNonNull(stage);
        Job job = running();
        var wait = new Wait(job);
        synchronized (lock) {
            if (job.wait != null) throw new IllegalStateException("当前 Lua 帧已在等待");
            job.wait = wait;
            wait.arm();
        }
        // 宿主任务可能永不结束。超时或取消后，未完成的外部阶段不能继续持有调用帧。
        var reference = new WeakReference<>(wait);
        try {
            stage.whenComplete((data, error) -> {
                Wait active = reference.get();
                if (active != null) active.receive(data, error);
            });
        } catch (RuntimeException failure) {
            wait.receive(null, failure);
        }
    }

    List<DataValue> takeResult() {
        Job job = running();
        Wait wait;
        synchronized (lock) {
            wait = job.wait;
            if (wait == null || !wait.ready) throw new IllegalStateException("当前等待尚未完成");
            job.wait = null;
        }
        if (wait.failure != null) throw new CompletionException(wait.failure);
        return List.copyOf(wait.values);
    }

    private record Delay(long due, Job job, CompletableFuture<Void> future) {}

    @Override
    public CompletionStage<Void> delay(long count) {
        if (count < 0) throw new IllegalArgumentException("等待刻数不能为负");
        Job job = running();
        synchronized (lock) {
            if (count == 0) {
                if (job.yield == null) job.yield = new CompletableFuture<>();
                return job.yield.minimalCompletionStage();
            }
            if (timers.size() >= MAX_TASKS) throw new IllegalStateException("Lua 定时等待已满");
            long due = count > Long.MAX_VALUE - ticks ? Long.MAX_VALUE : ticks + count;
            var delay = new Delay(due, job, new CompletableFuture<>());
            job.delays.add(delay);
            timers.add(delay);
            return delay.future.minimalCompletionStage();
        }
    }

    @Override
    public void tick() {
        var due = new ArrayList<Delay>();
        synchronized (lock) {
            if (closed) return;
            ticks++;
            if (!replayBacklog.isEmpty() && live.size() + admitting < MAX_REQUESTS && boundaries < MAX_TASKS) {
                var library = replayBacklog.removeFirst();
                atBoundary(library, library::replayPendingCalls);
            }
            while (!timers.isEmpty() && timers.element().due <= ticks) {
                var delay = timers.remove();
                delay.job.delays.remove(delay);
                if (delay.job.wait != null) delay.job.wait.arm();
                due.add(delay);
            }
        }
        for (var delay : due) {
            if (delay.job.cancelled) delay.future.cancel(false);
            else delay.future.complete(null);
        }
    }

    @Override
    public boolean cancel(LuaRef.Frame frame) {
        Frame accepted = owned(frame);
        synchronized (lock) {
            Job job = live.get(accepted);
            return job != null && job.cancel();
        }
    }

    @Override
    public int cancelFrames(LuaRef owner) {
        Objects.requireNonNull(owner);
        synchronized (lock) {
            var queue = queues.get(owner);
            int count = 0;
            if (queue != null) for (Job job : queue) if (job.cancel()) count++;
            return count;
        }
    }

    @Override
    public void close() {
        boolean interrupted = false;
        synchronized (lock) {
            if (!closed) {
                closed = true;
                replayBacklog.clear();
                live.values().forEach(Job::cancel);
                workers.shutdown();
                serial.shutdown();
            }
            // 不能在执行线程上等自己退出。
            if (schedulerThread.get() != null) return;
            while (admitting > 0) {
                try {
                    lock.wait();
                } catch (InterruptedException ignored) {
                    interrupted = true;
                }
            }
        }
        workers.close();
        serial.close();
        if (interrupted) Thread.currentThread().interrupt();
    }
}

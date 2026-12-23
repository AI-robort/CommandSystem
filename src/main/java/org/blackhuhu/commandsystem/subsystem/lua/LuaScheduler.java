package org.blackhuhu.commandsystem.subsystem.lua;

import net.neoforged.fml.util.thread.SidedThreadGroups;
import org.blackhuhu.commandsystem.api.subsystem.lua.LuaSlice;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.backend.command.CommandScope;
import org.blackhuhu.commandsystem.util.Side;
import org.jetbrains.annotations.ApiStatus;
import org.squiddev.cobalt.LuaError;

import java.lang.ref.WeakReference;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.Supplier;

/** 本端的工作池只排就绪 Ref。一个 Ref 每轮只交给执行器一个片段，挂起的帧不占线程。 */
@ApiStatus.Internal
public final class LuaScheduler implements AutoCloseable {
    static final int WORKER_SLICE = 16_000;
    static final int WORKERS = Math.clamp(Runtime.getRuntime().availableProcessors() - 1, 2, 8);
    private final ExecutorService workers;
    private final ExecutorService shared;
    private volatile boolean closed;

    LuaScheduler(Side side) {
        workers = Executors.newFixedThreadPool(WORKERS, factory(side, "worker"));
        shared = Executors.newSingleThreadExecutor(factory(side, "shared"));
    }

    private static ThreadFactory factory(Side side, String role) {
        var group = switch (side) {
            case CLIENT -> SidedThreadGroups.CLIENT;
            case SERVER -> SidedThreadGroups.SERVER;
            case COMMON -> throw new IllegalArgumentException("Lua 调度器需要具体逻辑端");
        };
        var sequence = new AtomicInteger();
        return work -> {
            var thread = group.newThread(work);
            thread.setName("CommandSystem-Lua-" + side + "-" + role + "-" + sequence.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    public Lane newLane() { return new Lane(); }

    /** 由底层 Ref 独占，不按临时玩家视图或字符串 ID 分队。只在队列锁内变更排队状态。 */
    public final class Lane {
        private final LinkedHashSet<Job> ready = new LinkedHashSet<>();
        private final CompletableFuture<Void> drained = new CompletableFuture<>();
        private boolean posted;
        private boolean stopping;
        private Job running;

        private Lane() {}

        /** prepare 在每次进 VM 前取得账号快照。commit 在退出 VM 后提交，并返回锁外投递的通知。 */
        public synchronized Job submit(CommandScope commands, Supplier<LuaSlice> prepare,
                                       BiFunction<List<ValueContainer>, Throwable, Runnable> commit) {
            if (stopping || closed) throw new IllegalStateException("Lua 调度器已停止");
            var job = new Job(this, commands, prepare, commit);
            ready.add(job);
            dispatch();
            return job;
        }

        private void dispatch() {
            if (posted || stopping || closed || ready.isEmpty()) return;
            posted = true;
            boolean serial = ready.getFirst().transferring();
            (serial ? shared : workers).execute(() -> turn(serial));
        }

        private void turn(boolean serial) {
            Job job;
            synchronized (this) {
                // 已投递后队首可能被取消。重新选择线程，不能在共享线程上执行普通宿主。
                if (stopping || closed || ready.isEmpty() || ready.getFirst().transferring() != serial) {
                    posted = false;
                    dispatch();
                    return;
                }
                running = job = ready.removeFirst();
            }

            Runnable notify = null;
            boolean again = false;
            boolean entered = false;
            CompletionStage<?> pending = null;
            try {
                var slice = job.prepare.get();
                synchronized (this) {
                    if (job.cancelled || stopping || closed) return;
                    job.slice = slice;
                    entered = true;
                }
                List<ValueContainer> result;
                try (var ignored = job.commands.enter()) {
                    result = slice.resume(WORKER_SLICE);
                }
                notify = job.commit.apply(result, null);
                again = result == null;
                if (again) pending = slice.suspension();
            } catch (Throwable error) {
                synchronized (this) {
                    // 关服时尚未取得账号快照的队首仍在排队，不可把停止接单当成脚本失败。
                    if (job.cancelled || stopping && !entered) return;
                }
                again = false;
                // 异常不能把 Lua 栈和整张账号对象图带到业务调用方。
                var problem = error instanceof LuaError
                        ? new LuaCodeLibrary.Failure("LUA_RUNTIME_ERROR", LuaValues.diagnostic(error)) : error;
                notify = job.commit.apply(null, problem);
            } finally {
                boolean drainedNow;
                synchronized (this) {
                    running = null;
                    posted = false;
                    drainedNow = stopping;
                    if (again && !stopping && !closed && !job.cancelled) {
                        if (pending == null) ready.add(job);
                        else job.listen(pending);
                    }
                    dispatch();
                }
                if (drainedNow) drained.complete(null);
            }
            if (notify != null) notify.run();
        }

        /** 停止接受和唤醒，等待正在执行的片段交还执行权。不得在这里等待挂起的宿主。 */
        public synchronized CompletionStage<Void> stop() {
            stopping = true;
            ready.clear();
            if (running == null) drained.complete(null);
            else if (running.slice != null) running.slice.interrupt();
            return drained.minimalCompletionStage();
        }
    }

    /** 生命周期由所属 Ref 的调用记录持有。外部异步对象只弱引用一次等待。 */
    public static final class Job {
        private final Lane lane;
        private final CommandScope commands;
        private final Supplier<LuaSlice> prepare;
        private final BiFunction<List<ValueContainer>, Throwable, Runnable> commit;
        private LuaSlice slice;
        private boolean cancelled;
        private Object waitId;

        private Job(Lane lane, CommandScope commands, Supplier<LuaSlice> prepare,
                    BiFunction<List<ValueContainer>, Throwable, Runnable> commit) {
            this.lane = lane;
            this.commands = commands;
            this.prepare = prepare;
            this.commit = commit;
        }

        private boolean transferring() { return slice != null && slice.transferring(); }

        private void listen(CompletionStage<?> stage) {
            var reference = new WeakReference<>(this);
            var token = waitId = new Object();
            stage.whenComplete((value, failure) -> {
                var job = reference.get();
                if (job != null) job.wake(token);
            });
        }

        private void wake(Object token) {
            synchronized (lane) {
                if (cancelled || lane.stopping || waitId != token) return;
                waitId = null;
                lane.ready.add(this);
                lane.dispatch();
            }
        }

        public void cancel() {
            synchronized (lane) {
                cancelled = true;
                waitId = null;
                lane.ready.remove(this);
                if (slice != null) slice.cancel();
            }
        }
    }

    @Override public void close() {
        closed = true;
        workers.shutdown();
        shared.shutdown();
    }
}

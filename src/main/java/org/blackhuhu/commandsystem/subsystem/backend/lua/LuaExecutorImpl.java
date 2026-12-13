package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.blackhuhu.commandsystem.api.sub_system.lua.lua_code_library.LuaCodeLibrary;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.*;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaInstance;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaRef;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.RunSide;
import org.squiddev.cobalt.LuaError;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * 每端一个 VM。锁只保护调度状态，执行、绑定值树和宿主回调都在锁外进行。
 * 只有会话队首可以取得现场，只有上一片段解除绑定后才能移交同一个协程。
 */
public final class LuaExecutorImpl implements LuaExecutor, AutoCloseable {
    private static final int WORKERS = Math.clamp(Runtime.getRuntime().availableProcessors() - 1, 2, 8);
    private final LuaModuleImpl module;
    private final ExecutorService workers, serial;
    private final ScheduledThreadPoolExecutor clock;
    private final ThreadLocal<LuaCall> current = new ThreadLocal<>();
    private final ThreadLocal<LuaCodeLibrary> boundary = new ThreadLocal<>();
    private final Set<LuaCall> fileCalls = new LinkedHashSet<>();
    private volatile Thread serialThread;
    private volatile Object pulse;
    private volatile boolean closed;

    private final Set<LuaSession> sessions = ConcurrentHashMap.newKeySet();
    private final Map<LuaRef, LuaSession> owners = new IdentityHashMap<>();
    private final RoundRobin fresh = new RoundRobin(), resumed = new RoundRobin();
    private final LinkedHashSet<LuaCall> shared = new LinkedHashSet<>();
    private final Map<Object, Integer> liveByGroup = new HashMap<>();
    private int submitted, contexts, running;
    private boolean preferResume, serialBusy;

    private final Map<LuaCodeLibrary, Integer> executing = new IdentityHashMap<>();
    private final Map<LuaCodeLibrary, Deque<Runnable>> boundaries = new IdentityHashMap<>();
    private int operations;
    // 只有串行线程分析共享上值和清除版本缓存。各工作线程只读本会话已发布的分析结果。
    private final Map<LuaInstance.Version, PreparedVersion> versions = new IdentityHashMap<>();

    static final class PreparedVersion {
        final LuaInstance.Version version;
        final StaticAccess access;
        private int users;

        private PreparedVersion(LuaInstance.Version version, StaticAccess access) {
            this.version = version;
            this.access = access;
        }
    }

    private final Map<String, Set<LuaCall>> waiting = new HashMap<>();
    private record Delay(long due, CompletableFuture<Void> result) {}
    // 单次调用的时钟随帧结束。监听读取的时钟随订阅结束，可跨越发起帧或刷新帧。
    private final Map<Object, List<Delay>> delays = new IdentityHashMap<>();
    private long ticks;
    private int timerCount;

    LuaExecutorImpl(LuaModuleImpl module) {
        this.module = module;
        LuaThreadAccess.requireIsolation(module.kernel().state());
        String name = "CommandSystem Lua " + module.side();
        workers = Executors.newFixedThreadPool(WORKERS, Thread.ofPlatform().daemon()
                .inheritInheritableThreadLocals(false).name(name + " worker ", 1).factory());
        serial = Executors.newSingleThreadExecutor(task -> {
            serialThread = Thread.ofPlatform().daemon().inheritInheritableThreadLocals(false)
                    .name(name + " serial").unstarted(task);
            return serialThread;
        });
        clock = new ScheduledThreadPoolExecutor(1, Thread.ofPlatform().daemon().name(name + " timer").factory());
        clock.setRemoveOnCancelPolicy(true);
        clock.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    }

    @Override public RunSide side() { return module.side(); }
    @Override public int workerCount() { return WORKERS; }
    @Override public LuaFrame currentFrame() { return current.get(); }
    @Override @Deprecated public Thread luaThread() {
        if (serialThread == null || closed) throw new IllegalStateException("Lua 串行线程未运行");
        return serialThread;
    }
    @Override public Object currentPulse() { return pulse; }
    @Override public LuaLimits limits() { return LuaLimits.DEFAULT_EXECUTION; }

    synchronized void attach(LuaSession session) {
        if (closed) throw new IllegalStateException("Lua 执行器已关闭");
        if (session.owner != null && owners.putIfAbsent(session.owner, session) != null) {
            throw new IllegalStateException("该 Ref 已绑定执行队列");
        }
        sessions.add(session);
    }

    synchronized void post(Runnable action) {
        if (!closed) serial.execute(action);
    }

    boolean atBoundary(LuaCodeLibrary library) { return boundary.get() == library; }

    synchronized List<LuaRef.Invocation> pending(LuaCodeLibrary library) {
        return fileCalls.stream().filter(call -> call.session.library == library)
                .map(LuaCall::invocation).toList();
    }

    @Override public synchronized <T> CompletionStage<T> atBoundary(LuaCodeLibrary library, Supplier<T> operation) {
        if (library == null || library.runtime().module() != module || closed || operations >= limits().workQueueLimit()) {
            return CompletableFuture.failedFuture(new IllegalStateException("代码库归属不符、执行器已关闭或任务已满"));
        }
        var result = new CompletableFuture<T>();
        operations++;
        var queue = boundaries.computeIfAbsent(library, ignored -> new ArrayDeque<>());
        queue.addLast(() -> {
            T value = null;
            Throwable failure = null;
            try {
                if (closed) throw new CancellationException();
                boundary.set(library);
                value = operation.get();
            } catch (Throwable error) {
                failure = error;
            } finally {
                boundary.remove();
                synchronized (this) {
                    operations--;
                    queue.removeFirst();
                    if (queue.isEmpty()) boundaries.remove(library);
                    else serial.execute(queue.getFirst());
                    dispatch();
                    shutdownIfIdle();
                }
            }
            if (failure == null) result.complete(value);
            else result.completeExceptionally(failure);
        });
        if (queue.size() == 1 && !executing.containsKey(library)) serial.execute(queue.getFirst());
        return result;
    }

    @Override public void activate(LuaFrame frame) {
        if (!(frame instanceof LuaCall call) || call.executor != this || call.runner != Thread.currentThread()
                || current.get() != null) throw new IllegalStateException("不能跨执行器或重入 Lua 帧");
        current.set(call);
        try {
            for (var value : call.callStack()) call.bind(value, call.bindings().get(value));
        } catch (RuntimeException | Error failure) {
            deactivate(call);
            throw failure;
        }
    }

    @Override public void deactivate(LuaFrame frame) {
        LuaCall call = current.get();
        if (call == null || frame != call) throw new IllegalStateException("帧未激活");
        try { call.detachRoutes(); } finally { current.remove(); }
    }

    /** 每个库只从自己的队首取一个，再移到末尾。跳过达到额度或正在发布版本的库。 */
    private static final class RoundRobin {
        private final LinkedHashMap<Object, LinkedHashSet<LuaCall>> groups = new LinkedHashMap<>();

        void add(LuaCall call) {
            groups.computeIfAbsent(call.session.group, ignored -> new LinkedHashSet<>()).add(call);
        }

        void remove(LuaCall call) {
            var key = call.session.group;
            var group = groups.get(key);
            if (group != null && group.remove(call) && group.isEmpty()) groups.remove(key);
        }

        LuaCall take(Predicate<LuaCall> eligible) {
            var iterator = groups.entrySet().iterator();
            while (iterator.hasNext()) {
                var entry = iterator.next();
                var queue = entry.getValue();
                var call = queue.getFirst();
                if (!eligible.test(call)) continue;
                iterator.remove();
                queue.removeFirst();
                if (!queue.isEmpty()) groups.put(call.session.group, queue);
                return call;
            }
            return null;
        }
    }

    @Override public void submit(LuaFrame frame) {
        if (!(frame instanceof LuaCall call) || call.executor != this) throw new IllegalArgumentException("帧来自其他执行器");
        if (!call.session.accepting()) throw new IllegalStateException("Lua 调用来源已失效");
        synchronized (this) {
            if (closed || call.session.closed() || call.session.draining || call.submitted || submitted >= limits().queueLimit()) {
                throw new IllegalStateException("执行器已关闭、重复提交或队列已满");
            }
            call.submitted = true;
            if (call.invocation() != null && call.session.gui == null && call.ownerRef() instanceof LuaFileRef ref
                    && ref.watch != null) fileCalls.add(call);
            submitted++;
            var queue = call.session.pending;
            queue.add(call);
            if (queue.size() == 1) fresh.add(call);
            dispatch();
        }
    }

    private boolean available(LuaCall call) {
        return !call.session.closed() && !boundaries.containsKey(call.session.library);
    }

    private LuaCall nextNew() {
        if (contexts >= limits().liveFrameLimit()) return null;
        return fresh.take(call -> available(call) && (side() != RunSide.SERVER
                || liveByGroup.getOrDefault(call.session.group, 0) < limits().liveFrameLimit() - 32));
    }

    private void dispatch() {
        if (closed) return;
        while (running < WORKERS) {
            LuaCall call = preferResume ? resumed.take(this::available) : nextNew();
            if (call == null) call = preferResume ? nextNew() : resumed.take(this::available);
            if (call == null) break;
            preferResume = !call.admitted;
            if (!call.admitted) {
                call.admitted = true;
                contexts++;
                liveByGroup.merge(call.session.group, 1, Integer::sum);
                call.ready();
                if (call.needsPreparation()) {
                    shared.add(call);
                    continue;
                }
            }
            launch(call, false);
        }
        if (!serialBusy) {
            var iterator = shared.iterator();
            while (iterator.hasNext()) {
                var call = iterator.next();
                if (!available(call)) continue;
                iterator.remove();
                launch(call, true);
                break;
            }
        }
    }

    private void launch(LuaCall call, boolean onSerial) {
        call.scheduled = true;
        var library = call.session.library;
        if (library != null) executing.merge(library, 1, Integer::sum);
        if (onSerial) {
            serialBusy = true;
            serial.execute(() -> run(call, true));
        } else {
            running++;
            workers.execute(() -> run(call, false));
        }
    }

    // 同版的所有会话只分析一次。准备新版失败时，不替换之前成功的分析。
    private void prepare(LuaCall call) throws LuaError {
        var version = call.rootVersion();
        var next = versions.get(version);
        if (next == null) {
            next = new PreparedVersion(version, StaticAccess.analyze(module.kernel().state(), version));
            versions.put(version, next);
        }
        next.users++;
        releaseVersion(call.session);
        call.session.prepared = next;
    }

    private void releaseVersion(LuaSession session) {
        var previous = session.prepared;
        if (previous != null && --previous.users == 0) versions.remove(previous.version);
        session.prepared = null;
    }

    private void run(LuaCall call, boolean onSerial) {
        Throwable error = null;
        long start = System.nanoTime();
        try {
            if (closed || !call.allowed()) call.interrupt();
            else if (onSerial && call.needsPreparation()) prepare(call);
            else {
                call.runner = Thread.currentThread();
                activate(call);
                try { call.run(start); }
                finally { deactivate(call); }
            }
            if (!call.session.live()) call.interrupt();
        } catch (Throwable failure) {
            error = failure;
        } finally {
            call.runner = null;
            call.nanos += System.nanoTime() - start;
            if (call.nanos >= limits().budgetNanos()) error = new IllegalStateException("Lua 调用超出执行预算", error);
            returned(call, onSerial, error);
        }
    }

    private synchronized void returned(LuaCall call, boolean onSerial, Throwable error) {
        call.scheduled = false;
        if (onSerial) serialBusy = false;
        else running--;
        var library = call.session.library;
        if (library != null && decrement(executing, library) && boundaries.containsKey(library)) {
            serial.execute(boundaries.get(library).getFirst());
        }
        if (call.yields != null) {
            for (var owner : call.yields) advance(owner, true);
            call.yields = null;
        }
        if (closed || call.killed || call.session.closed()) finish(call, LuaFrame.State.CANCELLED, null);
        else if (error != null) finish(call, LuaFrame.State.FAILED, error);
        else if (call.state() == LuaFrame.State.RUNNING) finish(call, LuaFrame.State.DONE, null);
        else {
            if (call.state() == LuaFrame.State.SUSPENDED && call.pendingWake != null) {
                call.wake(call.pendingWake);
                call.pendingWake = null;
            }
            if (call.state() == LuaFrame.State.READY) {
                if (call.transferring()) shared.add(call);
                else resumed.add(call);
            }
        }
        dispatch();
        shutdownIfIdle();
    }

    private static <K> boolean decrement(Map<K, Integer> counts, K key) {
        if (counts.merge(key, -1, Integer::sum) != 0) return false;
        counts.remove(key);
        return true;
    }

    ScheduledFuture<?> alarm(LuaSlice slice) {
        return clock.schedule(slice.interruptForResume(), limits().sliceNanos(), TimeUnit.NANOSECONDS);
    }

    @Override public synchronized void suspend(LuaFrame frame, String... names) {
        if (names.length == 0) throw new IllegalArgumentException("需要等待键");
        if (!(frame instanceof LuaCall call) || call.executor != this || call.inSerial()
                || closed || call.killed || !call.keys.isEmpty() || call.pendingWake != null
                || (current.get() != call && (call.state() != LuaFrame.State.READY || call.scheduled
                        || call.wakeEvent() != null))) {
            throw new IllegalStateException("当前帧不可挂起");
        }
        call.keys = Set.of(names);
        resumed.remove(call);
        shared.remove(call);
        for (String key : call.keys) waiting.computeIfAbsent(key, unused -> new HashSet<>()).add(call);
        call.suspend();
    }

    synchronized void waitForHost(LuaCall call, String key) {
        suspend(call, key);
        call.hostKey = key;
        if (!delays.containsKey(call)) startTimeout(call);
    }

    private void startTimeout(LuaCall call) {
        String key = call.hostKey;
        call.timer = clock.schedule(() -> onEvent(new LuaEvent(key, new LuaReply(null,
                new TimeoutException("异步宿主超时")), 0)), 30, TimeUnit.SECONDS);
    }

    private void clearWait(LuaCall call) {
        if (call.timer != null) call.timer.cancel(false);
        call.timer = null;
        call.hostKey = null;
        for (String key : call.keys) {
            var group = waiting.get(key);
            group.remove(call);
            if (group.isEmpty()) waiting.remove(key);
        }
        call.keys = Set.of();
    }

    @Override public synchronized void schedule(LuaFrame frame, long delayMillis) {
        if (delayMillis < 0) throw new IllegalArgumentException("负数延迟");
        String key = UUID.randomUUID().toString();
        suspend(frame, key);
        ((LuaCall) frame).timer = clock.schedule(() -> onEvent(LuaEvent.of(key, 0)), delayMillis, TimeUnit.MILLISECONDS);
    }

    @Override public synchronized void onEvent(LuaEvent event) {
        if (closed) return;
        var group = waiting.get(event.key());
        if (group == null) return;
        for (LuaCall call : List.copyOf(group)) {
            clearWait(call);
            // 事件到达时宿主可能尚未从 yield 退出，不能提前改写运行帧或再次调度。
            if (call.scheduled || call.state() != LuaFrame.State.SUSPENDED) call.pendingWake = event;
            else {
                call.wake(event);
                if (call.transferring() || call.needsPreparation()) shared.add(call);
                else resumed.add(call);
            }
        }
        dispatch();
    }

    @Override public synchronized CompletionStage<Void> delay(long count) {
        if (count < 0) throw new IllegalArgumentException("负数延迟");
        LuaCall call = current.get();
        if (call == null || call.atomicDepth() != 0 || closed || timerCount >= limits().workQueueLimit()) {
            throw new IllegalStateException("当前帧不能等待或定时队列已满");
        }
        var result = new CompletableFuture<Void>();
        Object owner = call.reading == null ? call : call.reading;
        var delay = new Delay(count == 0 ? 0 : Math.addExact(ticks, count), result);
        delays.computeIfAbsent(owner, unused -> new ArrayList<>()).add(delay);
        if (count == 0) {
            if (call.yields == null) call.yields = new HashSet<>();
            call.yields.add(owner);
        }
        timerCount++;
        return result;
    }

    // 零刻只在片段归还后交付。其他游戏刻定时器由心跳推进，绝不在调度锁内执行宿主续体。
    private void advance(Object owner, boolean returned) {
        var pending = delays.get(owner);
        if (pending == null) return;
        pending.removeIf(delay -> {
            if (delay.due == 0 ? !returned : delay.due > ticks) return false;
            timerCount--;
            serial.execute(() -> delay.result.complete(null));
            return true;
        });
        if (pending.isEmpty()) {
            delays.remove(owner);
            if (owner instanceof LuaCall call && call.hostKey != null && call.timer == null) startTimeout(call);
        }
    }

    @Override public void beat(Object tick) {
        Objects.requireNonNull(tick);
        synchronized (this) {
            if (closed || pulse == tick) return;
            pulse = tick;
            ticks++;
            for (var owner : List.copyOf(delays.keySet())) advance(owner, false);
        }
        for (var session : sessions) session.checkSource();
    }

    synchronized void cancelDelays(Object owner) {
        var pending = delays.remove(owner);
        if (pending != null) {
            timerCount -= pending.size();
            serial.execute(() -> pending.forEach(delay -> delay.result.cancel(false)));
        }
    }

    private void finish(LuaCall call, LuaFrame.State state, Throwable failure) {
        clearWait(call);
        cancelDelays(call);
        fresh.remove(call);
        resumed.remove(call);
        shared.remove(call);
        if (call.admitted) {
            contexts--;
            decrement(liveByGroup, call.session.group);
        }
        submitted--;
        fileCalls.remove(call);
        var session = call.session;
        boolean head = session.pending.getFirst() == call;
        session.pending.remove(call);
        call.finish(state, failure);
        if ((session.closed() || session.draining) && session.pending.isEmpty()) release(session);
        else if (head && !session.closed() && !session.pending.isEmpty()) fresh.add(session.pending.getFirst());
    }

    synchronized void cancel(LuaCall call) {
        if (call.isDone()) return;
        call.interrupt();
        if (!call.scheduled) {
            finish(call, LuaFrame.State.CANCELLED, null);
            dispatch();
        }
    }

    synchronized void drain(LuaSession session) {
        session.draining = true;
        if (session.pending.isEmpty()) release(session);
        shutdownIfIdle();
    }

    synchronized void detach(LuaSession session) {
        if (!sessions.contains(session)) return;
        for (var call : List.copyOf(session.pending)) {
            call.interrupt();
            if (!call.scheduled) finish(call, LuaFrame.State.CANCELLED, null);
        }
        if (session.pending.isEmpty()) release(session);
        dispatch();
        shutdownIfIdle();
    }

    private void release(LuaSession session) {
        if (!sessions.remove(session)) return;
        if (session.owner != null) owners.remove(session.owner);
        serial.execute(() -> {
            releaseVersion(session);
            session.dispose();
        });
    }

    @Override public void cancelFrames(LuaRef owner) {
        Objects.requireNonNull(owner);
        LuaSession session;
        synchronized (this) { session = owners.get(owner); }
        if (session != null) session.close();
    }

    public void closeSessions() {
        if (!closed) module.closeFiles();
        for (var session : List.copyOf(sessions)) session.close();
    }

    private void shutdownIfIdle() {
        if (closed && sessions.isEmpty() && operations == 0) {
            for (var owner : List.copyOf(delays.keySet())) cancelDelays(owner);
            workers.shutdown();
            clock.shutdownNow();
            serial.shutdown();
        }
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        closeSessions();
        shutdownIfIdle();
    }
}

package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaEvent;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaFrame;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.*;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaFunctionRegistry;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_runtime.LuaRuntime;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_value.ValueContainer;
import org.blackhuhu.commandsystem.util.infrastructure.MarkPool;
import org.squiddev.cobalt.*;

import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.*;

/** 临时脚本或一次监听回执。每帧独占协程、等待键、返回数据和调用 ID。 */
final class LuaCall implements LuaFrame, LuaFrame.ExecutionContext {
    private final UUID callId = UUID.randomUUID();
    private final int id = MarkPool.next(this);
    final LuaSession session;
    final LuaExecutorImpl executor;
    private final LuaValueTable node;
    private LuaInstance.Version rootVersion;
    private LuaRef.Invocation invocation;
    private final Map<LuaValueTable, LuaInstance.Version> bindings = new IdentityHashMap<>();
    private final Deque<LuaValueTable> stack = new ArrayDeque<>();
    private final Map<LuaInstance, LuaValueTable> bound = new IdentityHashMap<>();
    private final CountDownLatch finished = new CountDownLatch(1);
    private final LuaListener listener;
    private String source;
    private LuaReply initial;
    private volatile LuaSlice slice;
    private final boolean refresh;
    private Throwable error;
    private List<ValueContainer> results = List.of();
    private int depth;
    private boolean deferredWait;
    private long deadline;
    private LuaEvent event;
    private volatile State state = State.QUEUED;
    volatile boolean killed;
    // 调度器锁下维护。回执可能在 LuaThread.yield 返回之前就已到达。
    boolean submitted, admitted, scheduled;
    volatile Thread runner;
    LuaEvent pendingWake;
    LuaListener reading;
    Set<Object> yields;
    Set<String> keys = Set.of();
    String hostKey;
    long nanos;
    ScheduledFuture<?> timer;

    LuaCall(LuaSession session, LuaValueTable node, String source, LuaListener listener, LuaReply reply) {
        this(session, node, source, listener, reply, null);
    }

    LuaCall(LuaSession session, LuaValueTable node, String source, LuaListener listener, LuaReply reply, LuaFileNode pinned) {
        this.session = session;
        this.executor = session.module.executor();
        this.source = source;
        this.listener = listener;
        this.initial = reply;
        this.refresh = listener != null && reply == null;
        if (session.owner == null) {
            this.node = null;
        } else {
            // 调用在入队时固定一代版本及拓扑，挂起期间的发布只影响之后的调用。
            var root = pinned == null ? session.owner.rootValue() : pinned;
            rootVersion = root instanceof LuaFileNode file ? file.image : Objects.requireNonNull(session.owner.version());
            this.node = node == null ? root : node;
            if ((pinned == null && session.owner.version() != rootVersion) || (listener != null && listener.version != rootVersion)) {
                throw new IllegalStateException("提交期间 Ref 版本已改变");
            }
            capture(root, rootVersion);
            if (!bindings.containsKey(this.node)) throw new IllegalArgumentException("值节点已失效");
            stack.push(this.node);
        }
    }

    private void capture(LuaValueTable values, LuaInstance.Version version) {
        if (values.ownerRef() != session.owner || values.instance() != version.instance()
                || bindings.putIfAbsent(values, version) != null) {
            throw new IllegalArgumentException("值节点与 Ref 或已捕获版本不匹配");
        }
        // 只沿根版本固定的依赖图展开，不能在热更新中混用子页的最新版本。
        for (var child : version.instances().values()) {
            var target = values.children().get(child.instance());
            if (target == null) throw new IllegalArgumentException("值树缺少依赖节点");
            capture(target, child);
        }
    }

    boolean allowed() {
        return !killed && session.live() && (listener == null || slice != null || listener.active());
    }

    LuaInstance.Version rootVersion() { return rootVersion; }
    boolean needsPreparation() {
        return rootVersion != null && (session.prepared == null || session.prepared.version != rootVersion);
    }

    boolean transferring() { return slice != null && slice.transferring(); }
    boolean inSerial() { var active = slice; return active != null && active.serial(); }
    boolean outOfTime() { return System.nanoTime() - deadline >= 0; }

    void interrupt() {
        killed = true;
        var active = slice;
        if (active != null) active.interrupt();
    }

    void run(long start) throws LuaError {
        deadline = start + (executor.limits().budgetNanos() - nanos);
        state = State.RUNNING;
        if (refresh) {
            listener.refresh(this);
            return;
        }
        var kernel = session.module.kernel();
        Varargs args = Constants.NONE;
        if (slice == null) {
            var access = session.prepared == null ? null : session.prepared.access;
            if (invocation != null) {
                var fn = version().codeTable().rawget(invocation.function()).checkFunction();
                args = ValueFactory.varargsOf(invocation.arguments().stream().map(HostValues::toLua).toList());
                slice = new LuaSlice(kernel.state(), fn, access, this);
            } else if (listener == null) {
                var code = kernel.compile(source, "@session");
                slice = new LuaSlice(kernel.state(), kernel.createClosure(code, session.environment()), access, this);
                source = null;
            } else {
                slice = new LuaSlice(kernel.state(), listener.function(), access, this);
                args = initial.values(true);
                initial = null;
            }
        }
        if (killed) return;
        Varargs out;
        if (slice.transferring()) {
            out = slice.resumeSerial(args, () -> killed || !session.live() || outOfTime());
        } else {
            var alarm = executor.alarm(slice);
            try { out = slice.resume(args); }
            finally { alarm.cancel(false); }
        }
        if (out == null) {
            if (state != State.SUSPENDED) state = State.READY;
        } else if (slice.finished()) {
            if (depth != 0) throw new IllegalStateException("Lua 调用结束时仍在原子区间内");
            state = State.RUNNING;
            if (listener == null) {
                var values = new ArrayList<ValueContainer>(out.count());
                for (int i = 1; i <= out.count(); i++) values.add(ValueContainer.ofLua(out.arg(i)));
                results = List.copyOf(values);
            }
        } else if (state != State.SUSPENDED) {
            throw new IllegalStateException("Lua 让出时没有登记等待");
        }
    }

    void waitFor(CompletableFuture<?> result) {
        String key = UUID.randomUUID().toString();
        executor.waitForHost(this, key);
        var target = new WeakReference<>(executor);
        result.whenComplete((value, failure) -> {
            var scheduler = target.get();
            if (scheduler != null) scheduler.onEvent(new LuaEvent(key, new LuaReply(value, failure), 0));
        });
    }

    LuaReply takeReply() {
        var reply = (LuaReply) event.snapshot();
        event = null;
        return reply;
    }

    void suspend() {
        if (depth > 0) {
            deferredWait = true;
            return;
        }
        state = State.SUSPENDED;
        event = null;
        if (slice != null) slice.interrupt();
    }
    void ready() { state = State.READY; }
    void wake(LuaEvent event) { this.event = event; state = State.READY; }

    void finish(State terminal, Throwable failure) {
        slice = null;
        rootVersion = null;
        pendingWake = null;
        // 已完成帧允许查询最后一次唤醒的事件。内部宿主回执和未完成的等待不对外保留。
        if (terminal != State.DONE || event != null && event.snapshot() instanceof LuaReply) event = null;
        initial = null;
        source = null;
        error = failure;
        stack.clear();
        bound.clear();
        bindings.clear();
        state = terminal;
        finished.countDown();
        if (listener != null && (!refresh || failure != null)) executor.post(() -> {
            if (failure != null) System.getLogger(LuaCall.class.getName()).log(System.Logger.Level.WARNING,
                    "Lua 监听回调执行失败", failure);
            if (refresh) listener.stop();
            else listener.completed();
        });
    }

    @Override public UUID callId() { return callId; }
    @Override public int id() { return id; }
    @Override public State state() { return state; }
    void entry(LuaRef.Invocation request) { invocation = request; }
    @Override public LuaRef.Invocation invocation() { return invocation; }
    @Override public LuaFunctionRegistry.Context caller() {
        if (isDone()) throw new IllegalStateException("调用已结束");
        return new LuaCaller(session, callId, true, null);
    }
    @Override public LuaRef ownerRef() { return session.owner; }
    @Override public LuaRuntime runtime() { return session.owner == null ? null : session.owner.runtime(); }
    @Override public LuaInstance instance() { return node == null ? null : node.instance(); }
    @Override public LuaInstance.Version version() { return bindings.get(node); }
    @Override public LuaValueTable valueTable() { return node; }
    @Override public LuaValueTable currentValueTable() { return stack.peek(); }
    @Override public List<LuaValueTable> callStack() { return List.copyOf(stack.reversed()); }
    @Override public Map<LuaValueTable, LuaInstance.Version> bindings() { return Collections.unmodifiableMap(bindings); }
    @Override public ExecutionContext context() { return this; }
    @Override public int atomicDepth() { return depth + (inSerial() ? 1 : 0); }
    @Override public LuaEvent wakeEvent() { return event; }
    @Override public List<ValueContainer> results() { return state == State.DONE ? results : List.of(); }
    @Override public boolean isDone() { return state == State.DONE || state == State.FAILED || state == State.CANCELLED; }
    @Override public ValueContainer result() {
        return state != State.DONE ? null : results.isEmpty() ? ValueContainer.nil() : results.getFirst();
    }
    @Override public Throwable error() { return state == State.FAILED ? error : null; }
    @Override public List<String> log() { return error() == null ? List.of() : List.of(error.toString()); }
    @Override public void await() throws InterruptedException { finished.await(); }
    @Override public boolean await(long timeout, TimeUnit unit) throws InterruptedException {
        if (timeout < 0) throw new IllegalArgumentException("等待时长不能为负");
        return finished.await(timeout, unit);
    }
    @Override public void kill() { executor.cancel(this); }

    @Override public boolean isActive() { return executor.currentFrame() == this; }
    private void checkActive() {
        if (!isActive()) throw new IllegalStateException("当前帧未激活");
    }
    @Override public void beginAtomic() { checkActive(); depth++; }
    @Override public void endAtomic() {
        checkActive();
        if (depth == 0) throw new IllegalStateException("原子区间不匹配");
        depth--;
        if (depth == 0 && deferredWait) {
            deferredWait = false;
            suspend();
        }
    }

    @Override public void enter(LuaValueTable target) {
        checkActive();
        bind(target, bindings.get(target));
        stack.push(target);
    }

    @Override public void leave() {
        checkActive();
        var old = stack.pop().instance();
        unload(old);
        for (var previous : stack) {
            if (previous.instance() == old) { bind(previous, bindings.get(previous)); break; }
        }
    }

    @Override public LuaValueTable boundValue(LuaInstance instance) { return bound.get(instance); }
    @Override public Map<LuaValueTable, LuaTable> routes() {
        var routes = new IdentityHashMap<LuaValueTable, LuaTable>();
        bound.values().forEach(value -> routes.put(value, value.scriptTable()));
        return Collections.unmodifiableMap(routes);
    }
    @Override public void bind(LuaValueTable values, LuaInstance.Version version) {
        checkActive();
        if (version == null || version != bindings.get(values)) throw new IllegalArgumentException("节点版本不匹配");
        version.bind(values);
        bound.put(values.instance(), values);
    }
    @Override public void unbind(LuaInstance instance, LuaInstance.Version version) {
        checkActive();
        if (bound.containsKey(instance) && bindings.get(bound.get(instance)) == version) unload(instance);
    }
    @Override public void unload(LuaInstance instance) {
        checkActive();
        var value = bound.remove(instance);
        if (value != null) bindings.get(value).unbind(ownerRef());
    }

    void detachRoutes() {
        for (var instance : List.copyOf(bound.keySet())) unload(instance);
    }
}

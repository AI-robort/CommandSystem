package org.blackhuhu.commandsystem.subsystem.lua;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.jetbrains.annotations.ApiStatus;
import org.squiddev.cobalt.*;
import org.squiddev.cobalt.debug.DebugFrame;
import org.squiddev.cobalt.debug.Upvalue;
import org.squiddev.cobalt.function.LuaFunction;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.squiddev.cobalt.Lua.*;

/** Cobalt 调用片段。协程切换时 current 跟随最深层的协程，线程只在一个执行片段内绑定。 */
@ApiStatus.Internal
public final class LuaSlice implements org.blackhuhu.commandsystem.api.subsystem.lua.LuaSlice {
    private static final int MAX_CALL_POLLS = 1024 * LuaScheduler.WORKER_SLICE;
    private final LuaState state;
    private final LuaThread root;
    private final AtomicBoolean leased = new AtomicBoolean();
    private static final ThreadLocal<LuaSlice> ACTIVE = new ThreadLocal<>();
    public LuaThread current;
    public volatile boolean interrupted;
    private LuaKernelImpl kernel;
    private LuaImage image;
    private final Map<String, LuaFields> locals = new HashMap<>();
    Hosts hosts;
    LuaEnvironment.Observer observe;
    StaticUndo.Readers readers;
    private Set<Upvalue> sharedReads;
    // 只缓存按名转发的 Lua 入口，实际调用时重新取得 Java 函数。
    Map<String, LuaValue> hostViews;
    private Map<String, DataObject> inputs = Map.of();
    private Varargs arguments = Constants.NONE;
    private boolean initializing;
    private boolean failed;
    private boolean serial;
    private volatile boolean cancelled;
    private volatile CompletableFuture<List<ValueContainer>> waiting;

    boolean initializing() { return initializing; }
    boolean serial() { return serial; }

    void await(CompletableFuture<List<ValueContainer>> result) {
        if (waiting != null) throw new IllegalStateException("Lua 片段正在等待");
        waiting = result.thenApply(List::copyOf);
    }

    @Override public boolean waiting() {
        var pending = waiting;
        return !finished() && pending != null && !pending.isDone();
    }

    @Override public CompletionStage<?> suspension() {
        var pending = waiting;
        return pending == null || pending.isDone() ? null : pending.minimalCompletionStage();
    }

    List<ValueContainer> takeResult() {
        var result = waiting;
        if (result == null || !result.isDone()) throw new IllegalStateException("Lua 宿主尚未返回");
        waiting = null;
        return result.join();
    }

    // 共享操作推迟时间片抢占，但必须遵守独立的硬上限。
    private int pollsLeft = -1;
    private boolean exhausted;

    private void deferPreemption(int pollLimit) {
        if (pollLimit <= 0 || pollsLeft != -1) throw new IllegalArgumentException("invalid static budget");
        pollsLeft = pollLimit;
    }

    private int slice = -1;
    private int callPolls;
    private void sliceBudget(int checks) {
        if (checks <= 0) throw new IllegalArgumentException("需要正数时间片");
        slice = checks;
    }

    public boolean pollInterrupt() {
        if (cancelled) return true;
        if (returnPoint != null && shared == null && current == root
                && current.getDebugState().getStack() == returnPoint
                && (returnPc < 0 || returnPoint.pc == returnPc)) {
            returnPoint = null;
            backToPool = true;
            return true;
        }
        if (slice >= 0 && slice-- == 0) return true;
        // 按实际 VM 检查次数结算，挂起、串行移交和恢复都不重置累计量。
        if (++callPolls > MAX_CALL_POLLS) return true;
        if (pollsLeft < 0) return interrupted;
        if (pollsLeft > 0) {
            --pollsLeft;
            return false;
        }
        exhausted = true;
        return true;
    }

    static LuaSlice current() { return ACTIVE.get(); }

    public static LuaSlice active(LuaState state) {
        LuaSlice frame = current();
        return frame != null && frame.state == state ? frame : null;
    }

    LuaSlice(LuaState state, LuaThread root) {
        this.state = state;
        this.root = current = root;
    }

    LuaSlice(LuaState state, LuaFunction function) {
        this(state, new LuaThread(state, function));
    }

    LuaSlice(LuaKernelImpl kernel, LuaImage image, LuaFunction function, Set<Upvalue> shared,
             List<ValueContainer> args, DataObject fields) {
        this(kernel.state, function);
        this.kernel = kernel;
        this.image = image;
        this.inputs = Map.of(image.path, fields);
        this.arguments = LuaValues.thaw(args);
        this.shared = shared;
    }

    LuaState state() { return state; }

    LuaFields fields(LuaImage page) {
        return locals.computeIfAbsent(page.path, key -> new LuaFields(inputs.get(key)));
    }

    @Override public void refresh(Map<String, DataObject> current, Hosts hosts) {
        this.hosts = hosts;
        if (inputs == current) return;
        locals.forEach((path, values) -> values.refresh(current.get(path)));
        inputs = current;
    }

    @Override public Map<String, DataObject> changes() {
        var result = new HashMap<String, DataObject>();
        locals.forEach((path, values) -> {
            var fields = values.changes();
            if (!fields.values().isEmpty()) result.put(path, fields);
        });
        return result;
    }

    static Varargs initialize(LuaState state, LuaFunction function) throws LuaError {
        var slice = new LuaSlice(state, function);
        slice.initializing = true;
        slice.sliceBudget(1_000_000);
        var values = slice.run(Constants.NONE);
        if (values == null || !slice.finished()) throw LuaValues.error("顶层初始化挂起或超出执行限额");
        return values;
    }

    private Set<Upvalue> shared;
    private boolean transfer;
    @Override public boolean transferring() { return !finished() && transfer; }
    private void enterSerial() { serial = true; slice = -1; shared = null; transfer = false; pollsLeft = -1; }

    private DebugFrame returnPoint;
    private int returnPc = -1;
    private boolean backToPool;
    private void rejoin(Set<Upvalue> cells) {
        serial = false;
        shared = cells;
        pollsLeft = -1;
        backToPool = false;
    }

    // 顶层直接 x=x+常量 或 t.k=t.k+常量。匹配同一单元、同一临时寄存器及同一常量键。
    // 仅当后续代码不再直接访问共享单元时，才在写回后让出串行线程。
    private boolean simpleUpdate(DebugFrame d) {
        var p = d.closure.getPrototype();
        var code = p.code;
        int pc = d.pc;
        if (pc < 0 || pc + 3 >= code.length) return false;
        int load = code[pc], math = code[pc+1], write = code[pc+2];
        int reg = GETARG_A(load);
        if (p.getLocalName(reg+1, pc) != null || GETARG_A(math)!=reg || GETARG_B(math)!=reg
                || !ISK(GETARG_C(math)) || (GET_OPCODE(math)!=OP_ADD && GET_OPCODE(math)!=OP_SUB)) return false;
        boolean scalar = GET_OPCODE(load)==OP_GETUPVAL && GET_OPCODE(write)==OP_SETUPVAL
            && GETARG_A(write)==reg && GETARG_B(load)==GETARG_B(write);
        boolean field = GET_OPCODE(load)==OP_GETTABUP && GET_OPCODE(write)==OP_SETTABUP
            && GETARG_B(load)==GETARG_A(write) && ISK(GETARG_C(load))
            && GETARG_C(load)==GETARG_B(write) && GETARG_C(write)==reg;
        if (!scalar && !field) return false;
        for (int i=pc+3; i<code.length; i++) {
            int ins=code[i];
            int index = switch(GET_OPCODE(ins)) {
                case OP_GETUPVAL, OP_SETUPVAL, OP_GETTABUP -> GETARG_B(ins);
                case OP_SETTABUP -> GETARG_A(ins);
                default -> -1;
            };
            if (index>=0 && shared.contains(d.closure.getUpvalue(index))) return false;
            if ((GET_OPCODE(ins)==OP_JMP || GET_OPCODE(ins)==OP_FORLOOP || GET_OPCODE(ins)==OP_TFORLOOP)
                && i+1+GETARG_sBx(ins)<=pc+2) return false;
        }
        return true;
    }

    // 只拆分顶层直接调用、无参数且不传出结果的简单叶函数。不能把任意一条写入当作操作结束。
    private DebugFrame safeReturn() {
        if (current != root) return null;
        var stack = root.getDebugState();
        var body = stack.getFrame(0);
        var parent = stack.getFrame(1);
        returnPc = -1;
        if (parent == null && body.closure != null && simpleUpdate(body)) {
            returnPc = body.pc + 3;
            return body;
        }
        if (parent == null || parent.closure == null || stack.getFrame(2) != null || body.closure == null)
            return null;
        int call = parent.closure.getPrototype().code[parent.pc];
        if (GET_OPCODE(call) != OP_CALL || GETARG_B(call) != 1 || GETARG_C(call) != 1) return null;
        var p = body.closure.getPrototype();
        if (p.parameters != 0 || p.isVarArg) return null;
        for (int i = 0; i < p.upvalues(); i++)
            if (!shared.contains(body.closure.getUpvalue(i))) return null;
        for (int ins : p.code) {
            switch (GET_OPCODE(ins)) {
                case OP_GETUPVAL, OP_SETUPVAL, OP_GETTABUP, OP_SETTABUP, OP_ADD, OP_SUB,
                     OP_LOADK, OP_MOVE, OP_MUL, OP_DIV -> {}
                case OP_RETURN -> { if (GETARG_B(ins) != 1) return null; }
                default -> { return null; }
            }
        }
        return parent;
    }

    public static void beforeAccess(Upvalue cell) throws LuaError, UnwindThrowable {
        var frame = current();
        if (frame == null) return;
        if (frame.observe != null && frame.image.shared(cell)) {
            if (frame.sharedReads == null) frame.sharedReads = new HashSet<>();
            frame.sharedReads.add(cell);
        }
        if (frame.shared == null || !frame.shared.contains(cell)) return;
        frame.returnPoint = frame.safeReturn();
        frame.transfer = true;
        frame.state.handleInterrupt(); // 当前 LuaState 的处理器固定返回 SUSPEND
        throw new IllegalStateException("shared access requires a suspending interrupt handler");
    }

    /** 外部线程只向指定现场投递中断，不能依赖调用方的线程绑定。 */
    @Override public void interrupt() { interrupted = true; }

    /** 撤销只打标，不能在账号许可内等待工作线程或修改其协程栈。 */
    @Override public void cancel() { cancelled = true; }

    private void checkActive() {
        if (cancelled) throw new CancellationException("Lua 片段已取消");
        if (kernel != null) kernel.checkOpen();
    }

    @Override public boolean finished() {
        return cancelled || failed || root.getStatus() == LuaThread.Status.DEAD;
    }

    /** 只推进一个片段。null 表示中断、移交或等待，空列表表示调用已完成且没有返回值。 */
    @Override public List<ValueContainer> resume(int budget) throws LuaError {
        if (!leased.compareAndSet(false, true)) throw new IllegalStateException("Lua 片段正在执行");
        try {
            checkActive();
            if (waiting()) throw new IllegalStateException("Lua 宿主尚未返回");
            if (finished()) throw new IllegalStateException("Lua 片段已结束");
            sliceBudget(budget);
            var input = arguments;
            arguments = Constants.NONE;
            try {
                if (!transfer) {
                    var result = run(input);
                    return result == null || !finished() ? null : LuaValues.freeze(result);
                }
                var notifications = new ArrayList<Runnable>();
                List<ValueContainer> result;
                synchronized (kernel.sharedAccess) {
                    checkActive();
                    result = runShared(input, notifications);
                }
                notifications.forEach(Runnable::run);
                return result;
            } catch (LuaError | RuntimeException | Error failure) {
                failed = true;
                throw failure;
            }
        } finally {
            leased.set(false);
        }
    }

    private List<ValueContainer> runShared(Varargs input, List<Runnable> notifications) throws LuaError {
        var protectedCells = shared;
        enterSerial();
        deferPreemption(50_000);
        var undo = image.backup();
        try {
            var result = run(input);
            if (exhausted) throw LuaValues.error("Lua 共享操作超出执行限额");
            if (!backToPool && (!finished() || result == null)) throw LuaValues.error("共享操作中不能挂起");
            // 返回的表可能仍由共享闭包持有，必须先取快照再交还执行权。
            var values = backToPool ? null : LuaValues.freeze(result);
            if (readers != null) {
                for (var snapshot : undo) snapshot.changed(readers, notifications);
                if (sharedReads != null) {
                    readers.subscribe(state, sharedReads, observe.mark());
                    sharedReads.clear();
                }
            }
            if (backToPool) rejoin(protectedCells);
            return values;
        } catch (LuaError | RuntimeException | Error failure) {
            for (var snapshot : undo) snapshot.restore();
            throw failure;
        }
    }

    private Varargs run(Varargs args) throws LuaError {
        LuaSlice previous = ACTIVE.get();
        ACTIVE.set(this);
        try {
            // VM 中断返回 null，恢复时需重入被打断的子协程。普通 yield 回到根协程。
            Varargs result = LuaThread.run(current, args);
            checkActive();
            if (callPolls > MAX_CALL_POLLS) throw new IllegalStateException("Lua 调用超过累计执行限额");
            if (result != null) current = root;
            return result;
        } finally {
            if (previous == null) ACTIVE.remove(); else ACTIVE.set(previous);
        }
    }
}

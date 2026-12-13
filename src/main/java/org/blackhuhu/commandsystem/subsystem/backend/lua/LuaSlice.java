package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.blackhuhu.commandsystem.api.sub_system.lua.lua_value.LuaValues;
import org.squiddev.cobalt.LuaError;
import org.squiddev.cobalt.LuaState;
import org.squiddev.cobalt.LuaThread;
import org.squiddev.cobalt.UnwindThrowable;
import org.squiddev.cobalt.Varargs;
import org.squiddev.cobalt.debug.DebugFrame;
import org.squiddev.cobalt.debug.Upvalue;
import org.squiddev.cobalt.function.LuaFunction;

import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import static org.squiddev.cobalt.Lua.*;

/** Cobalt 调用片段。协程切换时 current 跟随最深层的协程，线程只在一个执行片段内绑定。 */
public final class LuaSlice {
    static final int WORKER_SLICE = 16_000;
    private static final int MAX_CALL_POLLS = 1024 * WORKER_SLICE;
    private static final int MAX_SERIAL_POLLS = 50_000;
    private static final ThreadLocal<LuaSlice> ACTIVE = new ThreadLocal<>();

    private final LuaState state;
    private final LuaThread root;
    private final StaticAccess access;
    private final LuaCall owner;
    public LuaThread current;
    public volatile boolean interrupted;
    private long generation;
    private boolean leased;
    private volatile boolean serial;
    private boolean violation;
    private int polls;
    private int callPolls;
    private boolean transfer;
    private DebugFrame returnPoint;
    private int returnPc = -1;
    private boolean backToPool;

    LuaSlice(LuaState state, LuaFunction entry, StaticAccess access) {
        this(state, entry, access, null);
    }

    LuaSlice(LuaState state, LuaFunction entry, StaticAccess access, LuaCall owner) {
        this.state = state;
        this.root = current = new LuaThread(state, entry);
        this.access = access;
        this.owner = owner;
    }

    public LuaSlice(LuaState state, LuaFunction entry) {
        this(state, entry, null);
    }

    public static LuaSlice active(LuaState state) {
        LuaSlice frame = ACTIVE.get();
        return frame != null && frame.state == state ? frame : null;
    }

    /** 即使脚本用 pcall 接住错误，本次共享操作也不能提交。 */
    static void checkHostAllowed(LuaState state) throws LuaError {
        LuaSlice active = active(state);
        if (active != null && active.serial) {
            active.violation = true;
            throw LuaValues.utf8Error("共享操作中不能调用宿主");
        }
    }

    /** 时钟只针对即将运行的这一个片段。即使取消定时器时它已经出队，也不能中断下一片。 */
    synchronized Runnable interruptForResume() {
        long expected = generation;
        return () -> {
            synchronized (this) {
                if (expected == generation && !serial) interrupted = true;
            }
        };
    }

    /** 取消当前帧时直接定向通知，不能从取消线程操作 LuaState 的全局中断标记。 */
    synchronized void interrupt() {
        if (leased) interrupted = true;
    }

    /** 仅在本帧的解释器片段内调用。普通时间片不切开一次共享操作，取消和硬上限仍可终止它。 */
    public boolean pollInterrupt() {
        ++polls;
        if (++callPolls > MAX_CALL_POLLS || owner != null && owner.killed) return true;
        if (!serial) {
            // 原子区间保留到期信号，最后一层退出后的第一条指令再响应。
            // 普通时间片可推迟，累计预算和取消不可推迟。
            if (owner != null && owner.atomicDepth() > 0) return (polls & 255) == 0 && owner.outOfTime();
            return interrupted || polls > WORKER_SLICE;
        }
        if (interrupted || polls > MAX_SERIAL_POLLS) return true;
        if (returnPoint != null && current == root
                && current.getDebugState().getStack() == returnPoint
                && (returnPc < 0 || returnPoint.pc == returnPc)) {
            backToPool = true;
            return true;
        }
        return false;
    }

    public boolean transferring() { return transfer; }
    boolean serial() { return serial; }

    // 顶层直接 x=x+常量 或 t.k=t.k+常量。匹配同一单元、同一临时寄存器及同一常量键。
    // 仅当后续代码不再直接访问共享单元时，才在写回后让出串行线程。
    private boolean simpleUpdate(DebugFrame d) {
        var p = d.closure.getPrototype();
        var code = p.code;
        int pc = d.pc;
        if (pc < 0 || pc + 3 >= code.length) return false;
        int load = code[pc], math = code[pc + 1], write = code[pc + 2];
        int reg = GETARG_A(load);
        if (p.getLocalName(reg + 1, pc) != null || GETARG_A(math) != reg || GETARG_B(math) != reg
                || !ISK(GETARG_C(math)) || (GET_OPCODE(math) != OP_ADD && GET_OPCODE(math) != OP_SUB)) return false;
        boolean scalar = GET_OPCODE(load) == OP_GETUPVAL && GET_OPCODE(write) == OP_SETUPVAL
                && GETARG_A(write) == reg && GETARG_B(load) == GETARG_B(write);
        boolean field = GET_OPCODE(load) == OP_GETTABUP && GET_OPCODE(write) == OP_SETTABUP
                && GETARG_B(load) == GETARG_A(write) && ISK(GETARG_C(load))
                && GETARG_C(load) == GETARG_B(write) && GETARG_C(write) == reg;
        if (!scalar && !field) return false;
        for (int i = pc + 3; i < code.length; i++) {
            int ins = code[i];
            int opcode = GET_OPCODE(ins);
            int index = switch (opcode) {
                case OP_GETUPVAL, OP_SETUPVAL, OP_GETTABUP -> GETARG_B(ins);
                case OP_SETTABUP -> GETARG_A(ins);
                default -> -1;
            };
            if (index >= 0 && access.protects(d.closure.getUpvalue(index))) return false;
            if ((opcode == OP_JMP || opcode == OP_FORLOOP || opcode == OP_TFORLOOP)
                    && i + 1 + GETARG_sBx(ins) <= pc + 2) return false;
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
        if (body == null) return null;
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
            if (!access.protects(body.closure.getUpvalue(i))) return null;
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
        var frame = ACTIVE.get();
        if (frame == null || frame.serial || frame.access == null || !frame.access.protects(cell)) return;
        frame.returnPoint = frame.safeReturn();
        frame.transfer = true;
        frame.state.handleInterrupt(); // 当前 LuaState 的处理器固定返回 SUSPEND
        throw new IllegalStateException("共享访问要求 LuaState 支持挂起中断");
    }

    public boolean finished() {
        return root.getStatus() == LuaThread.Status.DEAD;
    }

    public Varargs resume(Varargs args) throws LuaError {
        acquire(false);
        try {
            return run(args);
        } finally {
            release();
        }
    }

    /** 串行线程取得队首后才备份。恢复同一协程，按确定的操作边界回池或执行至入口返回。 */
    Varargs resumeSerial(Varargs args, BooleanSupplier cancelled) throws LuaError {
        acquire(true);
        try {
            if (cancelled.getAsBoolean()) throw new CancellationException();
            var undo = access.backup();
            try {
                Varargs result = run(args);
                if (violation) throw LuaValues.utf8Error("共享操作中不能调用宿主");
                if (polls > MAX_SERIAL_POLLS) throw LuaValues.utf8Error("Lua 共享操作超出执行限额");
                if (!backToPool && (!finished() || result == null)) throw LuaValues.utf8Error("共享操作中不能挂起");
                access.verify(owner);
                if (cancelled.getAsBoolean()) throw new CancellationException();
                return result;
            } catch (LuaError | RuntimeException | Error failure) {
                try { undo.restore(); }
                catch (LuaError | RuntimeException rollback) { failure.addSuppressed(rollback); }
                throw failure;
            }
        } finally {
            returnPoint = null;
            release();
        }
    }

    private synchronized void acquire(boolean onSerialThread) {
        if (leased || finished()) throw new IllegalStateException("Lua 帧正在执行或已结束");
        if (onSerialThread != transfer) throw new IllegalStateException("Lua 帧执行位置不符");
        leased = true;
        serial = onSerialThread;
        violation = false;
        polls = 0;
        transfer = false;
        backToPool = false;
    }

    private synchronized void release() {
        generation++;
        interrupted = false;
        serial = false;
        leased = false;
    }

    private Varargs run(Varargs args) throws LuaError {
        LuaSlice previous = ACTIVE.get();
        ACTIVE.set(this);
        try {
            // VM 中断返回 null，恢复时重入被打断的子协程。普通 yield 回到根协程。
            Varargs result = LuaThread.run(current, args);
            if (callPolls > MAX_CALL_POLLS) throw new IllegalStateException("Lua 调用超过累计执行限额");
            if (result != null) current = root;
            return result;
        } finally {
            if (previous == null) ACTIVE.remove(); else ACTIVE.set(previous);
        }
    }
}

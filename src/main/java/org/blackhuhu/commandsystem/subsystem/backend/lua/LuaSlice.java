package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.squiddev.cobalt.*;
import org.squiddev.cobalt.debug.Upvalue;
import org.squiddev.cobalt.debug.DebugFrame;
import static org.squiddev.cobalt.Lua.*;
import java.util.Set;

import org.squiddev.cobalt.function.LuaFunction;
import java.util.concurrent.atomic.AtomicBoolean;

/** Cobalt 调用片段。协程切换时 current 跟随最深层的协程，线程只在一个执行片段内绑定。 */
public final class LuaSlice {
    static final int WORKER_SLICE = 16_000;
    private static final int MAX_CALL_POLLS = 1024 * WORKER_SLICE;
    private final LuaState state;
    private final LuaThread root;
    private final AtomicBoolean leased = new AtomicBoolean();
    private static final ThreadLocal<LuaSlice> ACTIVE = new ThreadLocal<>();
    public LuaThread current;
    public volatile boolean interrupted;

    // 共享操作推迟时间片抢占，但必须遵守独立的硬上限。
    private int pollsLeft = -1;
    private boolean exhausted;

    public void deferPreemption(int pollLimit) {
        if (pollLimit <= 0 || pollsLeft != -1) throw new IllegalArgumentException("invalid static budget");
        pollsLeft = pollLimit;
    }

    private int slice = -1;
    private int callPolls;
    public void sliceBudget(int checks) { slice = checks; }

    public boolean pollInterrupt() {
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

    public boolean budgetExhausted() { return exhausted; }

    public static LuaSlice active(LuaState state) {
        LuaSlice frame = ACTIVE.get();
        return frame != null && frame.state == state ? frame : null;
    }

    LuaSlice(LuaState state, LuaThread root) {
        this.state = state;
        this.root = current = root;
    }

    public LuaSlice(LuaState state, LuaFunction function) {
        this(state, new LuaThread(state, function));
    }

    private Set<Upvalue> shared;
    private boolean transfer;
    void bind(Set<Upvalue> shared) { this.shared = shared; }
    public boolean transferring() { return transfer; }
    public void enterSerial() { slice = -1; shared = null; transfer = false; pollsLeft = -1; }

    private DebugFrame returnPoint;
    private int returnPc = -1;
    private boolean backToPool;
    public boolean returningToPool() { return backToPool; }
    public void rejoin(Set<Upvalue> cells) {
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
        var frame = ACTIVE.get();
        if (frame == null || frame.shared == null || !frame.shared.contains(cell)) return;
        frame.returnPoint = frame.safeReturn();
        frame.transfer = true;
        frame.state.handleInterrupt(); // 当前 LuaState 的处理器固定返回 SUSPEND
        throw new IllegalStateException("shared access requires a suspending interrupt handler");
    }

    public boolean finished() {
        return root.getStatus() == LuaThread.Status.DEAD;
    }

    public Varargs resume(Varargs args) throws LuaError {
        if (!leased.compareAndSet(false, true)) throw new IllegalStateException("frame already running");
        try {
            if (root.getStatus() == LuaThread.Status.DEAD) throw new IllegalStateException("frame is dead");
            LuaSlice previous = ACTIVE.get();
            ACTIVE.set(this);
            try {
                // VM 中断返回 null，恢复时需重入被打断的子协程。普通 yield 回到根协程。
                Varargs result = LuaThread.run(current, args);
                if (callPolls > MAX_CALL_POLLS) throw new IllegalStateException("Lua 调用超过累计执行限额");
                if (result != null) current = root;
                return result;
            } finally {
                if (previous == null) ACTIVE.remove(); else ACTIVE.set(previous);
            }
        } finally {
            leased.set(false);
        }
    }
}

package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.backend.lua.*;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.file_web.ImportWebNode;
import org.blackhuhu.commandsystem.api.database.file_web.detail_file.LuaFileDetail;
import org.blackhuhu.commandsystem.api.database.lua_code_library.*;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.database.lua_code_library.*;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.data_object.DataObjectCodecImpl;
import org.squiddev.cobalt.*;
import org.squiddev.cobalt.compiler.*;
import org.squiddev.cobalt.function.*;
import org.squiddev.cobalt.interrupt.InterruptAction;
import org.squiddev.cobalt.lib.CoreLibraries;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.function.BiFunction;

import static org.squiddev.cobalt.Constants.NIL;

/** 一个逻辑端共享一个 Cobalt VM。当前协程和中断状态由 Mixin 路由到实际执行片段。 */
@Version("1.0.0")
@BackendMethod(key = LuaKernel.KEY, side = Side.COMMON)
public final class LuaKernelImpl implements LuaKernel {
    final LuaState state = LuaState.builder().interruptHandler(() -> InterruptAction.SUSPEND).build();
    final ThreadLocal<LuaExecution> running = new ThreadLocal<>();
    private final LuaExecutorImpl executor = new LuaExecutorImpl(this);
    private final LuaTable globals = new LuaTable();
    final Prototype wrapper;
    LuaValues values;
    private volatile LuaFunctionRegistryImpl registry;
    private Side side;
    private volatile boolean closed;
    private boolean initialized;
    BiFunction<DatabaseRegistry, String, CompletionStage<DataObject>> commands;

    public LuaKernelImpl() {
        try {
            CoreLibraries.standardGlobals(state);
            var base = state.globals();
            for (String name : List.of("assert", "error", "ipairs", "next", "pairs", "pcall", "select",
                    "tonumber", "tostring", "type", "unpack", "xpcall", "rawequal", "rawlen", "_VERSION")) {
                globals.rawset(name, base.rawget(name));
            }
            for (String name : List.of("math", "table", "string", "utf8")) {
                var lib = base.rawget(name).checkTable();
                if (name.equals("string")) lib.rawset("dump", NIL);
                if (name.equals("math")) {
                    lib.rawset("random", NIL);
                    lib.rawset("randomseed", NIL);
                }
                globals.rawset(name, readOnly(lib));
            }
            // pcall 的返回值需保留中间和末尾的 nil，挂起时由 Cobalt 保留此处的逻辑栈。
            wrapper = prototype("@<import>", """
                    enter()
                    local function finish(ok, ...)
                        leave()
                        if not ok then error((...), 0) end
                        return ...
                    end
                    return finish(pcall(fn, ...))
                    """);
        } catch (LuaError failure) { throw new IllegalStateException("Lua 标准库装载失败", failure); }
    }

    public synchronized void bind(Side side, DataObjectCodec objects,
                                  BiFunction<DatabaseRegistry, String, CompletionStage<DataObject>> commands) {
        if (side == Side.COMMON || closed) throw new IllegalStateException("需要有效的 Lua 逻辑端");
        if (registry != null) {
            if (this.side != side) throw new IllegalStateException("不能跨端绑定 Lua 核心");
            return;
        }
        var codecs = ((DataObjectCodecImpl) objects).registry();
        this.side = Objects.requireNonNull(side);
        this.commands = Objects.requireNonNull(commands);
        values = new LuaValues(codecs);
        registry = new LuaFunctionRegistryImpl(this, codecs);
        try { if (initialized) registry.reload(); }
        catch (RuntimeException failure) { registry = null; throw failure; }
    }

    @Override public synchronized void init(DataObject data) {
        if (closed) throw new IllegalStateException("Lua 核心已关闭");
        if (registry != null) registry.reload();
        initialized = true;
    }

    @Override public Side side() { return Objects.requireNonNull(side, "Lua 核心尚未绑定"); }
    @Override public LuaExecutorImpl executor() { return executor; }
    @Override public LuaFunctionRegistryImpl functions() { return Objects.requireNonNull(registry, "Lua 宿主尚未装配"); }

    Prototype prototype(String path, String source) {
        try {
            return LuaC.compile(state, new ByteArrayInputStream(source.getBytes(StandardCharsets.UTF_8)),
                    LuaString.valueOf(path.getBytes(StandardCharsets.UTF_8)));
        } catch (CompileException | LuaError error) {
            throw new IllegalArgumentException("Lua 编译失败 " + path + " / " + LuaValues.diagnostic(error), error);
        }
    }

    @Override public LuaInstance.Version compile(LuaCodePage page, ImportWebNode.Snapshot<LuaFileDetail> source,
                                                  Map<String, LuaInstance.Version> imports) {
        ready();
        if (!(page instanceof LuaCodePageImpl p) || p.library().kernel() != this) throw new IllegalArgumentException("其他核心的代码页");
        return p.library().prepare(p, source, imports, (previous, deps) ->
                new LuaImage(this, p, source, previous, deps)).version();
    }

    private void ready() {
        if (closed || registry == null || !initialized) throw new IllegalStateException("Lua 核心尚未就绪或已关闭");
        if (!((Object) state instanceof LuaThreadAccess)) {
            throw new IllegalStateException("Cobalt 未加载 CommandSystem 的线程隔离 Mixin");
        }
    }

    LuaExecution.Capture capture(LuaRef.ValueNode target, LuaRef.Invocation call) {
        ready();
        if (!(target.ownerRef() instanceof LuaRefImpl ref) || ref.library().kernel() != this) {
            throw new IllegalArgumentException("其他核心的 Lua Ref");
        }
        values.checkArguments(call.arguments());
        return ref.capture(target, call, LuaExecution.Capture::new);
    }

    LuaValue global(String name) {
        LuaValue value = globals.rawget(name);
        if (!value.isNil() || !registry.prefixes().contains(name)) return value;
        LuaTable table = new LuaTable();
        for (String method : registry.byPrefix(name)) table.rawset(method, new Host(name, method));
        return readOnly(table);
    }

    // 仅识别内核创建的代理。普通用户表即使有相同的字段也不能绕过共享访问检查。
    private static final LuaFunction READ_ONLY = LibFunction.createV((vm, args) -> {
        throw LuaValues.error("不能修改 Lua 能力表");
    });

    static boolean readOnlyCapability(LuaTable table) {
        LuaTable meta = table.getMetatable(null);
        return meta != null && meta.rawget(Constants.NEWINDEX) == READ_ONLY;
    }

    private LuaTable readOnly(LuaTable body) {
        LuaTable view = new LuaTable(), meta = new LuaTable();
        meta.rawset("__index", body);
        meta.rawset("__metatable", Constants.FALSE);
        meta.rawset("__newindex", READ_ONLY);
        view.setMetatable(state, meta);
        return view;
    }

    /** 异步等待只保存本帧的结果。回调不接触虚拟机，恢复时在原 Lua 栈中传播错误。 */
    private final class Host extends ResumableVarArgFunction<Void> {
        private final String prefix, method;
        Host(String prefix, String method) { this.prefix = prefix; this.method = method; }

        @Override protected Varargs invoke(LuaState vm, org.squiddev.cobalt.debug.DebugFrame frame, Varargs args)
                throws LuaError, UnwindThrowable {
            LuaExecution execution = running.get();
            if (execution == null) throw LuaValues.error("顶层初始化不能调用宿主");
            try {
                var stage = registry.invoke(prefix, method, execution.context(), values.freeze(args), execution.serial());
                var future = stage.toCompletableFuture();
                if (future.isDone()) return values.thaw(future.join());
                if (execution.serial()) throw LuaValues.error("共享操作中不能挂起");
                executor.suspend(stage);
                return LuaThread.yield(vm, Constants.NONE);
            } catch (RuntimeException failure) { throw hostError(failure); }
        }

        @Override public Varargs resume(LuaState vm, Void unused, Varargs ignored) throws LuaError {
            try { return values.thaw(executor.takeResult()); }
            catch (RuntimeException failure) { throw hostError(failure); }
        }

        private LuaError hostError(RuntimeException failure) {
            var cause = failure.getCause() == null ? failure : failure.getCause();
            return LuaValues.error(prefix + "." + method + " / " + cause.getMessage());
        }
    }

    @Override public void close() { closed = true; executor.close(); }
    @Override public void saveOnRelease() { close(); }
    @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) { return Optional.empty(); }
    @Override public boolean release(String key) { return false; }
}

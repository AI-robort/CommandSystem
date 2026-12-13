package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaLimits;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_kernel.LuaKernel;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaFunctionContainer;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_value.LuaValues;
import org.squiddev.cobalt.Constants;
import org.squiddev.cobalt.LuaError;
import org.squiddev.cobalt.LuaState;
import org.squiddev.cobalt.LuaString;
import org.squiddev.cobalt.LuaTable;
import org.squiddev.cobalt.LuaValue;
import org.squiddev.cobalt.Prototype;
import org.squiddev.cobalt.UnwindThrowable;
import org.squiddev.cobalt.Varargs;
import org.squiddev.cobalt.compiler.CompileException;
import org.squiddev.cobalt.compiler.LoadState;
import org.squiddev.cobalt.compiler.LuaC;
import org.squiddev.cobalt.debug.DebugFrame;
import org.squiddev.cobalt.function.Dispatch;
import org.squiddev.cobalt.function.LibFunction;
import org.squiddev.cobalt.function.LuaClosure;
import org.squiddev.cobalt.function.LuaFunction;
import org.squiddev.cobalt.function.ResumableVarArgFunction;
import org.squiddev.cobalt.interrupt.InterruptAction;
import org.squiddev.cobalt.lib.CoreLibraries;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 每端唯一的 VM。装配后共享只读入口，各帧使用独立的协程和环境路由。 */
public final class LuaKernelImpl implements LuaKernel {
    private static final LuaFunction READ_ONLY = LibFunction.createV((vm, args) -> {
        throw LuaValues.utf8Error("不能修改 Lua 只读表");
    });
    private static final int SOURCE_LIMIT = LuaLimits.DEFAULT_EXECUTION.sourceLimitBytes();
    private final LuaState state = LuaState.builder().interruptHandler(() -> InterruptAction.SUSPEND).build();
    private final LuaTable globals = new LuaTable();
    private final Map<String, LuaTable> hosts = new HashMap<>();

    public LuaKernelImpl() {
        try {
            CoreLibraries.standardGlobals(state);
            LuaTable base = state.globals();
            for (String name : List.of("assert", "error", "ipairs", "next", "pairs", "pcall", "select",
                    "tonumber", "tostring", "type", "unpack", "xpcall", "rawequal", "rawlen", "_VERSION")) {
                globals.rawset(name, base.rawget(name));
            }
            for (String name : List.of("math", "table", "string", "utf8")) {
                LuaTable library = base.rawget(name).checkTable();
                if (name.equals("string")) library.rawset("dump", Constants.NIL);
                if (name.equals("math")) {
                    library.rawset("random", Constants.NIL);
                    library.rawset("randomseed", Constants.NIL);
                }
                globals.rawset(name, readOnly(library));
            }
        } catch (LuaError failure) {
            throw new IllegalStateException("Lua 标准库装载失败", failure);
        }
    }

    LuaState state() { return state; }

    @Override public LuaTable globals() { return globals; }

    LuaTable environment() {
        return proxy(globals, LibFunction.create((LibFunction.ThreeArg) (vm, env, key, value) -> {
            if (!globals.rawget(key).isNil()) throw LuaValues.utf8Error("不能覆盖 Lua 全局入口");
            env.checkTable().rawset(key, value);
            return Constants.NIL;
        }));
    }

    private LuaTable readOnly(LuaTable body) {
        // 入口保存在代理之外，使已有字段的赋值同样触发 __newindex。
        return proxy(body, READ_ONLY);
    }

    static boolean readOnlyCapability(LuaTable table) {
        var meta = table.getMetatable(null);
        return meta != null && meta.rawget(Constants.NEWINDEX) == READ_ONLY;
    }

    private LuaTable proxy(LuaTable body, LuaFunction onWrite) {
        LuaTable view = new LuaTable(), meta = new LuaTable();
        meta.rawset("__index", body);
        meta.rawset("__newindex", onWrite);
        meta.rawset("__metatable", Constants.FALSE);
        view.setMetatable(state, meta);
        return view;
    }

    @Override public Prototype compile(String source, String sourceName) {
        if (source == null) throw new IllegalArgumentException("Lua 源码不能为空");
        if (source.length() > SOURCE_LIMIT) throw new IllegalArgumentException("Lua 源码超限 " + sourceName);
        return compile(source.getBytes(StandardCharsets.UTF_8), sourceName);
    }

    @Override public Prototype compile(InputStream in, String sourceName) {
        if (in == null) throw new IllegalArgumentException("Lua 源码流不能为空");
        try {
            return compile(in.readNBytes(SOURCE_LIMIT + 1), sourceName);
        } catch (IOException failure) {
            throw new IllegalArgumentException("读取 Lua 源码失败 " + sourceName, failure);
        }
    }

    private Prototype compile(byte[] bytes, String sourceName) {
        if (sourceName == null || sourceName.isBlank()) throw new IllegalArgumentException("Lua 源码名称不能为空");
        if (bytes.length > SOURCE_LIMIT) throw new IllegalArgumentException("Lua 源码超限 " + sourceName);
        try {
            return LuaC.compile(state, new ByteArrayInputStream(bytes),
                    LuaString.valueOf(sourceName.getBytes(StandardCharsets.UTF_8)));
        } catch (CompileException | LuaError failure) {
            throw new IllegalArgumentException("Lua 编译失败 " + sourceName + " / " + failure.getMessage(), failure);
        }
    }

    @Override public LuaClosure createClosure(Prototype prototype, LuaTable env) {
        return LoadState.interpretedFunction(Objects.requireNonNull(prototype), Objects.requireNonNull(env));
    }

    @Override public void install(String prefix, LuaFunctionContainer function) {
        String name = function.name();
        LuaFunctionRegistryImpl.checkPath(prefix, name);
        LuaValue entry = function.luaFunction();
        if (!(entry instanceof LuaFunction)) throw new IllegalArgumentException("Lua 入口必须是函数 " + prefix + "." + name);
        LuaTable group = hosts.computeIfAbsent(prefix, key -> {
            if (!globals.rawget(key).isNil()) throw new IllegalArgumentException("Lua 前缀已占用 " + key);
            LuaTable table = new LuaTable();
            globals.rawset(key, readOnly(table));
            return table;
        });
        if (!group.rawget(name).isNil()) throw new IllegalArgumentException("重复的 Lua 入口 " + prefix + "." + name);
        group.rawset(name, entry instanceof LuaHostFunction ? entry : guarded(entry));
    }

    // 手写工厂入口同样不能在共享段中提交外部操作。保留其原来的挂起及多返回值语义。
    private static LuaFunction guarded(LuaValue target) {
        return new ResumableVarArgFunction<Void>() {
            @Override protected Varargs invoke(LuaState vm, DebugFrame frame, Varargs args)
                    throws LuaError, UnwindThrowable {
                LuaSlice.checkHostAllowed(vm);
                return Dispatch.invoke(vm, target, args);
            }

            @Override public Varargs resume(LuaState vm, Void ignored, Varargs args) { return args; }
        };
    }
}

package org.blackhuhu.commandsystem.subsystem.lua;

import org.blackhuhu.commandsystem.api.subsystem.lua.LuaKernel;
import org.blackhuhu.commandsystem.api.subsystem.lua.LuaThreadAccess;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation.RegisterBackend;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.LuaFunction;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;
import org.jetbrains.annotations.ApiStatus;
import org.squiddev.cobalt.*;
import org.squiddev.cobalt.compiler.CompileException;
import org.squiddev.cobalt.compiler.LuaC;
import org.squiddev.cobalt.debug.DebugFrame;
import org.squiddev.cobalt.function.LibFunction;
import org.squiddev.cobalt.function.ResumableVarArgFunction;
import org.squiddev.cobalt.interrupt.InterruptAction;
import org.squiddev.cobalt.lib.CoreLibraries;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

import static org.squiddev.cobalt.Constants.NIL;

/** 一个逻辑端一个 Cobalt VM。只在装配期修改公共环境，业务闭包归账号，协程归调用。 */
@ApiStatus.Internal
@Version("1.0")
@RegisterBackend(key = LuaKernel.KEY, side = Side.COMMON)
public final class LuaKernelImpl implements LuaKernel {
    final LuaState state = LuaState.builder().interruptHandler(() -> InterruptAction.SUSPEND).build();
    final Object sharedAccess = new Object();
    private final LuaTable globals = new LuaTable();
    private final Map<String, LuaValue> publicHosts = new HashMap<>();
    private volatile Side side;
    private volatile boolean closed;

    public LuaKernelImpl() {
        if (!((Object) state instanceof LuaThreadAccess))
            throw new IllegalStateException("Cobalt 未加载 CommandSystem 的 Lua 隔离 Mixin");
        try {
            CoreLibraries.standardGlobals(state);
            var base = state.globals();
            for (String name : List.of("assert", "error", "ipairs", "next", "pairs", "pcall", "select",
                    "tonumber", "tostring", "type", "unpack", "xpcall", "rawequal", "rawlen", "_VERSION"))
                globals.rawset(name, base.rawget(name));
            for (String name : List.of("math", "table", "string", "utf8")) {
                var lib = base.rawget(name).checkTable();
                if (name.equals("string")) lib.rawset("dump", NIL);
                if (name.equals("math")) {
                    lib.rawset("random", NIL);
                    lib.rawset("randomseed", NIL);
                }
                publicHosts.put(name, group(name, lib));
            }
        } catch (LuaError error) {
            throw new IllegalStateException("Lua 标准库装载失败", error);
        }
    }

    @Override public void init(DataObject data) { checkOpen(); }

    /** 沿用本端选版结果。装入 Lua 的是函数入口，首次实际调用时才构造对应的 Java 宿主。 */
    @Override public synchronized void bind(Side side, Map<String, ? extends Supplier<LuaFunction>> hosts) {
        checkOpen();
        if (this.side != null) throw new IllegalStateException("Lua 核心已绑定 " + this.side);
        if (side != Side.CLIENT && side != Side.SERVER) throw new IllegalArgumentException("需要具体逻辑端");
        install(Map.copyOf(hosts));
        this.side = side;
    }

    @Override public Side side() {
        checkOpen();
        if (side == null) throw new IllegalStateException("Lua 核心尚未装配");
        return side;
    }

    /** 只缓存本端公共入口。组的成员在 Lua 读取时查询，允许同组混用公共和私有方法。 */
    private void install(Map<String, ? extends Supplier<LuaFunction>> selected) {
        for (var name : selected.keySet()) {
            if (!name.contains(".")) throw new IllegalArgumentException("Lua 函数缺少宿主组名 " + name);
            for (int dot = name.indexOf('.'); dot >= 0; dot = name.indexOf('.', dot + 1)) {
                var prefix = name.substring(0, dot);
                if (selected.containsKey(prefix))
                    throw new IllegalArgumentException("Lua 函数与函数组重名 " + prefix);
                publicHosts.computeIfAbsent(prefix, this::group);
            }
            publicHosts.put(name, new Host(name, selected.get(name)));
        }
    }

    /** 组和方法只捕获路径。即使被共享闭包保留，也按当前执行片段重新定位。 */
    private LuaTable group(String name) {
        return group(name, null);
    }

    private LuaTable group(String name, LuaTable standard) {
        return readOnly(LibFunction.create((LibFunction.TwoArg) (vm, table, key) -> {
            if (!(key instanceof LuaString)) return NIL;
            var part = LuaValues.name(key);
            if (part.isEmpty() || part.indexOf('.') >= 0) return NIL;
            var entry = host(name + "." + part);
            return entry.isNil() && standard != null ? standard.rawget(key) : entry;
        }));
    }

    private LuaValue host(String name) {
        var registered = publicHosts.get(name);
        if (registered != null) return registered;
        var slice = LuaSlice.active(state);
        if (slice == null || slice.hosts == null) return NIL;
        boolean method = slice.hosts.find(name) != null;
        if (!method && !slice.hosts.hasGroup(name)) return NIL;
        if (slice.hostViews == null) slice.hostViews = new HashMap<>();
        var entry = slice.hostViews.get(name);
        if (entry == null || (entry instanceof Host) != method) {
            entry = method ? new Host(name, null) : group(name);
            slice.hostViews.put(name, entry);
        }
        return entry;
    }

    void checkOpen() {
        if (closed) throw new IllegalStateException("Lua 核心已关闭");
    }

    @Override public Prototype compile(String path, String source) {
        side();
        try {
            var input = new ByteArrayInputStream(source.getBytes(StandardCharsets.UTF_8));
            return LuaC.compile(state, input, LuaValues.string("@" + path));
        } catch (CompileException | LuaError problem) {
            throw new LuaCodeLibrary.Failure("LUA_COMPILE_ERROR", path + " " + LuaValues.diagnostic(problem));
        }
    }

    @Override public Image assemble(String path, Prototype prototype, Map<String, Image> imports) throws LuaError {
        side();
        var pages = new HashMap<String, LuaImage>();
        imports.forEach((alias, child) -> {
            if (!(child instanceof LuaImage page) || !page.belongsTo(this))
                throw new IllegalArgumentException("依赖页来自其他 Lua 核心 " + alias);
            pages.put(alias, page);
        });
        return new LuaImage(this, path, prototype, Map.copyOf(pages));
    }

    LuaValue global(String name) {
        var entry = name.indexOf('.') < 0 ? host(name) : NIL;
        return entry.isNil() ? globals.rawget(LuaValues.string(name)) : entry;
    }

    private static final LibFunction READ_ONLY = LibFunction.createV((vm, args) -> {
        throw LuaValues.error("不能修改 Lua 能力表");
    });

    static boolean readOnlyCapability(LuaTable table) {
        var meta = table.getMetatable(null);
        return meta != null && meta.rawget(Constants.NEWINDEX) == READ_ONLY;
    }

    private LuaTable readOnly(LuaValue body) {
        var view = new LuaTable();
        var meta = new LuaTable();
        meta.rawset("__index", body);
        meta.rawset("__metatable", Constants.FALSE);
        meta.rawset("__newindex", READ_ONLY);
        view.setMetatable(state, meta);
        return view;
    }

    /** 回包只保存 Java 数据。恢复时由取得本片段执行权的线程转换为 Lua 返回值。 */
    private final class Host extends ResumableVarArgFunction<Void> {
        private final String name;
        private final Supplier<LuaFunction> target;
        Host(String name, Supplier<LuaFunction> target) {
            this.name = name;
            this.target = target;
        }

        @Override protected Varargs invoke(LuaState vm, DebugFrame frame, Varargs args)
                throws LuaError, UnwindThrowable {
            var slice = LuaSlice.active(vm);
            if (slice == null || slice.initializing()) throw LuaValues.error("顶层初始化不能调用宿主 " + name);
            if (slice.serial()) throw LuaValues.error("共享操作中不能发起宿主调用 " + name);
            try {
                var function = slice.hosts == null ? null : slice.hosts.find(name);
                if (function == null && target != null) function = target.get();
                if (function == null) throw LuaValues.error("Lua 私有函数已移除 " + name);
                var result = function.function(LuaValues.freeze(args)).toCompletableFuture();
                if (result.isDone()) return LuaValues.thaw(result.join());
                slice.await(result);
                return LuaThread.yield(vm, Constants.NONE);
            } catch (RuntimeException error) {
                throw LuaValues.error(name + " / " + error.getMessage());
            }
        }

        @Override public Varargs resume(LuaState vm, Void unused, Varargs args) throws LuaError {
            try {
                return LuaValues.thaw(Objects.requireNonNull(LuaSlice.active(vm)).takeResult());
            } catch (RuntimeException error) {
                throw LuaValues.error(name + " / " + error.getMessage());
            }
        }
    }

    @Override public boolean has(String key, Class<?> type, Class<?>... required) {
        if (key.isBlank() || !type.isInterface()) throw new IllegalArgumentException("需要有效的键和接口");
        for (var contract : required) if (!contract.isInterface()) throw new IllegalArgumentException("需要接口类型");
        return false;
    }
    @Override public boolean release(String key) { return false; }
    @Override public synchronized void saveOnRelease() { closed = true; }
}

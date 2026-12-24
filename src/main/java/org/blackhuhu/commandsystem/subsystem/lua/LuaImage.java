package org.blackhuhu.commandsystem.subsystem.lua;

import org.blackhuhu.commandsystem.api.subsystem.lua.LuaKernel;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.util.data_object.snapshot.LuaSnapshot;
import org.squiddev.cobalt.*;
import org.squiddev.cobalt.compiler.LoadState;
import org.squiddev.cobalt.debug.Upvalue;
import org.squiddev.cobalt.function.LibFunction;
import org.squiddev.cobalt.function.LuaFunction;

import java.util.*;

import static org.squiddev.cobalt.Constants.NIL;

/** 一个账号内同一版代码页的闭包。全局字段经当前片段定位，顶层 local 仍由闭包捕获。 */
final class LuaImage implements LuaKernel.Image {
    private final LuaKernelImpl kernel;
    final String path;
    private final LuaTable environment = new LuaTable();
    private final Map<String, LuaImage> imports;
    private final Map<String, LuaFunction> methods = new LinkedHashMap<>();
    private final Map<String, LuaSnapshot> defaults = new LinkedHashMap<>();
    private final Set<Upvalue> shared = Collections.newSetFromMap(new IdentityHashMap<>());
    private Map<String, LuaValue> initializing = new LinkedHashMap<>();

    LuaImage(LuaKernelImpl kernel, String path, Prototype prototype, Map<String, LuaImage> imports) throws LuaError {
        this.kernel = kernel;
        this.path = path;
        this.imports = imports;
        var meta = new LuaTable();
        meta.rawset("__index", LibFunction.create((LibFunction.TwoArg) (vm, table, key) -> read(LuaValues.name(key))));
        meta.rawset("__newindex", LibFunction.create((LibFunction.ThreeArg) (vm, table, key, value) -> {
            write(LuaValues.name(key), value);
            return NIL;
        }));
        meta.rawset("__metatable", Constants.FALSE);
        environment.setMetatable(kernel.state, meta);
        var result = LuaSlice.initialize(kernel.state, LoadState.interpretedFunction(prototype, environment));
        if (result.first() instanceof LuaFunction main) write("main", main);
        if (result.first() instanceof LuaTable exports) {
            for (LuaValue key = NIL;;) {
                var entry = exports.next(key);
                if ((key = entry.first()).isNil()) break;
                write(LuaValues.name(key), entry.arg(2));
            }
        }
        var limits = DataObjectTypeRegister.shared().limits();
        initializing.forEach((name, value) -> defaults.put(name, new LuaSnapshot(value, limits)));
        initializing = null;

        access().writes.forEach((key, write) -> {
            if (key instanceof Upvalue cell && (write || cell.getValue() instanceof LuaTable table
                    && !LuaKernelImpl.readOnlyCapability(table))) shared.add(cell);
        });
        for (var dependency : imports.values()) shared.addAll(dependency.shared);
    }

    private StaticAccess access() throws LuaError {
        return new StaticAccess(kernel.state, environment, methods.values());
    }

    boolean belongsTo(LuaKernelImpl owner) { return kernel == owner; }
    boolean shared(Upvalue cell) { return shared.contains(cell); }

    @Override public LuaSlice prepare(String function, List<ValueContainer> args, DataObject fields) {
        kernel.checkOpen();
        var method = methods.get(function);
        if (method == null) throw new LuaCodeLibrary.Failure("LUA_FUNCTION_NOT_FOUND", path + " " + function);
        return new LuaSlice(kernel, this, method, shared, args, fields);
    }

    private LuaValue read(String name) throws LuaError {
        if (initializing != null && initializing.containsKey(name)) return initializing.get(name);
        var child = imports.get(name);
        if (child != null) {
            if (initializing != null) throw LuaValues.error("顶层初始化期间不能访问依赖页 " + name);
            return child.environment;
        }
        var method = methods.get(name);
        if (method != null) return method;
        if (initializing == null) {
            var slice = current();
            if (slice.observe != null) slice.observe.field().accept(path, name);
            var value = slice.fields(this).read(name, defaults.get(name));
            if (value != null) return value;
        }
        return kernel.global(name);
    }

    private void write(String name, LuaValue value) throws LuaError {
        if (imports.containsKey(name)) throw LuaValues.error("不可覆盖导入 " + name);
        if (initializing == null) {
            if (methods.containsKey(name)) throw LuaValues.error("不可覆盖函数 " + name);
            current().fields(this).write(name, value);
        } else if (value instanceof LuaFunction method) {
            initializing.remove(name);
            methods.put(name, method);
        } else {
            methods.remove(name);
            initializing.put(name, value);
        }
    }

    private LuaSlice current() throws LuaError {
        var active = LuaSlice.active(kernel.state);
        if (active == null || active.initializing()) throw LuaValues.error("未绑定 Lua 调用现场");
        return active;
    }

    /** 仅在已经独占共享访问时备份。菱形依赖中同一页只捕获一次。 */
    List<StaticUndo> backup() throws LuaError {
        var pending = new ArrayDeque<LuaImage>();
        var visited = Collections.newSetFromMap(new IdentityHashMap<LuaImage, Boolean>());
        var backups = new ArrayList<StaticUndo>();
        pending.push(this);
        while (!pending.isEmpty()) {
            var page = pending.pop();
            if (!visited.add(page) || page.shared.isEmpty()) continue;
            backups.add(new StaticUndo(kernel.state, page.access()));
            pending.addAll(page.imports.values());
        }
        return backups;
    }
}

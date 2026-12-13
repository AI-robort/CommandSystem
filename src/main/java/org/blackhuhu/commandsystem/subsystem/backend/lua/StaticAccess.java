package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaInstance;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_value.LuaValues;
import org.squiddev.cobalt.Constants;
import org.squiddev.cobalt.LuaError;
import org.squiddev.cobalt.LuaState;
import org.squiddev.cobalt.LuaTable;
import org.squiddev.cobalt.LuaUserdata;
import org.squiddev.cobalt.LuaValue;
import org.squiddev.cobalt.Prototype;
import org.squiddev.cobalt.debug.Upvalue;
import org.squiddev.cobalt.function.LuaClosure;
import org.squiddev.cobalt.function.LuaFunction;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

import static org.squiddev.cobalt.Lua.GETARG_B;
import static org.squiddev.cobalt.Lua.GET_OPCODE;
import static org.squiddev.cobalt.Lua.OP_SETUPVAL;

/** 版本发布时合并所有入口的上值读写。工作线程只查上值身份，串行线程才遍历当前可变数据。 */
final class StaticAccess {
    private final LuaState state;
    private final Set<LuaTable> environments;
    private final List<LuaFunction> entries;
    private final Set<LuaFunction> published = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Upvalue> shared = Collections.newSetFromMap(new IdentityHashMap<>());

    static StaticAccess analyze(LuaState state, LuaInstance.Version root) throws LuaError {
        Set<LuaInstance.Version> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<LuaTable> environments = Collections.newSetFromMap(new IdentityHashMap<>());
        var entries = new ArrayList<LuaFunction>();
        var pending = new ArrayDeque<LuaInstance.Version>();
        pending.add(root);
        while (!pending.isEmpty()) {
            var version = pending.remove();
            if (!seen.add(version)) continue;
            pending.addAll(version.instances().values());
            environments.add(version.env());
            LuaTable code = version.codeTable();
            LuaValue key = Constants.NIL;
            while (true) {
                var pair = code.next(key);
                key = pair.first();
                if (key.isNil()) break;
                if (pair.arg(2) instanceof LuaFunction function) entries.add(function);
            }
        }
        return new StaticAccess(state, environments, entries);
    }

    static StaticAccess analyze(LuaState state, LuaTable environment, Collection<? extends LuaFunction> entries)
            throws LuaError {
        return new StaticAccess(state, Set.of(environment), entries);
    }

    private StaticAccess(LuaState state, Set<LuaTable> environments, Collection<? extends LuaFunction> entries)
            throws LuaError {
        this.state = state;
        this.environments = environments;
        this.entries = List.copyOf(entries);
        new Scan(null).writes.forEach((key, written) -> {
            if (key instanceof Upvalue cell && (written || cell.getValue() instanceof LuaTable table
                    && !LuaKernelImpl.readOnlyCapability(table))) shared.add(cell);
        });
    }

    boolean protects(Upvalue cell) { return shared.contains(cell); }

    /** 上一次操作可能增删子表。备份以本次进入串行队列后看到的引用图为准。 */
    StaticUndo backup() throws LuaError {
        return new StaticUndo(state, new Scan(Set.of()).writes);
    }

    /** 在提交前检查新引用。脚本入口及其导入方法只对本帧的节点路由有效。 */
    void verify(LuaCall call) throws LuaError {
        var privateValues = Collections.newSetFromMap(new IdentityHashMap<LuaValue, Boolean>());
        if (call != null) {
            // 私有子表或回调捕获的 local 也可能被传给页函数。不能让同一张可写表
            // 既能从私有工作线程直接访问，又能从另一 Ref 的共享上值访问。
            var pending = new ArrayDeque<LuaValue>();
            pending.add(call.session.environment());
            for (var node : call.bindings().keySet()) {
                pending.add(node.scriptTable());
                pending.add(node.valueTable());
            }
            for (var listener : call.session.listeners) {
                var callback = listener.captured();
                if (callback != null) pending.add(callback);
            }
            while (!pending.isEmpty()) {
                var value = pending.removeLast();
                if (environment(value) || published.contains(value)) continue;
                if (value instanceof LuaTable table && !LuaKernelImpl.readOnlyCapability(table)
                        && privateValues.add(table)) {
                    // 值表的元表由路由器持有，不能沿其进入共享代码表。
                    enqueueEntries(table, pending);
                } else if (value instanceof LuaClosure closure && privateValues.add(closure)) {
                    for (int i = 0; i < closure.getPrototype().upvalues(); i++) {
                        var cell = closure.getUpvalue(i);
                        if (!shared.contains(cell)) pending.add(cell.getValue());
                    }
                }
            }
        }
        new Scan(privateValues);
    }

    private static void enqueueEntries(LuaTable table, ArrayDeque<LuaValue> pending) throws LuaError {
        LuaValue key = Constants.NIL;
        while (true) {
            var pair = table.next(key);
            key = pair.first();
            if (key.isNil()) return;
            pending.add(key);
            pending.add(pair.arg(2));
        }
    }

    private boolean environment(LuaValue value) {
        return value == state.globals() || value instanceof LuaTable table && environments.contains(table);
    }

    private final class Scan {
        private final IdentityHashMap<Object, Boolean> writes = new IdentityHashMap<>();
        private final Set<LuaClosure> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        private final ArrayDeque<LuaValue> pending = new ArrayDeque<>();

        Scan(Set<LuaValue> privateTables) throws LuaError {
            pending.addAll(entries);
            while (!pending.isEmpty()) {
                LuaValue value = pending.removeLast();
                if (value instanceof LuaFunction function) {
                    if (privateTables == null) published.add(function);
                    else if (!published.contains(function)) throw LuaValues.utf8Error("共享上值不能保存未发布的方法入口");
                }
                if (privateTables != null && value instanceof LuaTable table && privateTables.contains(table)) {
                    throw LuaValues.utf8Error("共享上值不能保存 Ref 的私有值表或导入代理");
                }
                if (environment(value)) continue;
                if (value instanceof LuaClosure closure && visited.add(closure)) visit(closure);
                else if (value instanceof LuaTable table && !LuaKernelImpl.readOnlyCapability(table)
                        && writes.put(table, true) == null) visit(table);
                else if (value.isThread() || value instanceof LuaUserdata) {
                    throw new IllegalArgumentException("共享上值不能保存协程或宿主对象");
                }
            }
        }

        private void visit(LuaClosure closure) {
            var code = closure.getPrototype();
            var captures = new Upvalue[code.upvalues()];
            for (int i = 0; i < captures.length; i++) {
                Upvalue cell = captures[i] = closure.getUpvalue(i);
                LuaValue value = cell.getValue();
                if (!environment(value) && writes.putIfAbsent(cell, false) == null) pending.add(value);
            }
            scanWrites(code, captures);
        }

        private void visit(LuaTable table) throws LuaError {
            // 经子表、键、元表和别名间接写入时，整张可达表均需原位回滚。
            LuaTable meta = table.getMetatable(state);
            if (meta != null) pending.add(meta);
            enqueueEntries(table, pending);
        }

        private void scanWrites(Prototype code, Upvalue[] captures) {
            for (int instruction : code.code) {
                if (GET_OPCODE(instruction) != OP_SETUPVAL) continue;
                Upvalue cell = captures[GETARG_B(instruction)];
                if (cell == null) continue;
                if (environment(cell.getValue())) throw new IllegalArgumentException("不能替换共享环境");
                writes.put(cell, true);
            }
            // 内部函数可能写入祖先闭包的上值。函数本次调用的 local 不在页级共享范围内。
            for (var child : code.children) {
                var inherited = new Upvalue[child.upvalues()];
                for (int i = 0; i < inherited.length; i++) {
                    var info = child.getUpvalue(i);
                    if (!info.fromLocal()) inherited[i] = captures[info.index()];
                }
                scanWrites(child, inherited);
            }
        }
    }
}

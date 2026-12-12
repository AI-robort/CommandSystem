package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.squiddev.cobalt.*;
import org.squiddev.cobalt.debug.Upvalue;
import org.squiddev.cobalt.function.LuaClosure;
import org.squiddev.cobalt.function.LuaFunction;
import java.util.*;
import static org.squiddev.cobalt.Lua.*;

/** 页面发布时分析闭包和嵌套写入。串行操作按当时可达的上值和表建立回滚范围。 */
final class StaticAccess {
    private final LuaState state;
    private final LuaTable environment;
    private final Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<>());
    // 使用存储单元、表对象的身份。相同变量名或相同数字不代表同一份数据。
    final IdentityHashMap<Object, Boolean> writes = new IdentityHashMap<>();

    StaticAccess(LuaState state, LuaTable environment, Collection<? extends LuaFunction> entries) throws LuaError {
        this.state = state;
        this.environment = environment;
        for (var entry : entries) visit(entry);
    }

    private void visit(LuaValue value) throws LuaError {
        if (value == state.globals()) return;
        // 不遍历只读代理的元表，否则回滚会清空其他脚本也在读取的标准库。
        if (value instanceof LuaTable table && LuaKernelImpl.readOnlyCapability(table)) return;
        if (value.isThread() || value instanceof LuaUserdata)
            throw new IllegalArgumentException("共享上值不能保存协程或宿主对象");
        if (!(value instanceof LuaTable || value instanceof LuaFunction) || !visited.add(value)) return;
        if (value instanceof LuaClosure closure) {
            var code = closure.getPrototype();
            Upvalue[] captures = new Upvalue[code.upvalues()];
            for (int i = 0; i < captures.length; i++) {
                var cell = captures[i] = closure.getUpvalue(i);
                var captured = cell.getValue();
                if (captured == environment || captured == state.globals()) continue;
                writes.putIfAbsent(cell, false);
                visit(captured);
            }
            scanWrites(code, captures);
        } else if (value instanceof LuaTable table) {
            // 别名可能经局部变量、rawset、子表、元表传递，保守地独占整张可达表。
            writes.put(table, true);
            var meta = table.getMetatable(state);
            if (meta != null) visit(meta);
            LuaValue key = Constants.NIL;
            while (true) {
                Varargs item = table.next(key);
                key = item.first();
                if (key.isNil()) break;
                visit(key);
                visit(item.arg(2));
            }
        }
    }

    boolean reaches(LuaValue value) { return value != null && visited.contains(value); }

    private void scanWrites(Prototype code, Upvalue[] captures) {
        for (int instruction : code.code) {
            if (GET_OPCODE(instruction) != OP_SETUPVAL) continue;
            Upvalue cell = captures[GETARG_B(instruction)];
            if (cell == null) continue; // 由本次调用生成的局部值
            if (cell.getValue() == environment || cell.getValue() == state.globals()) throw new IllegalArgumentException("cannot replace _ENV");
            writes.put(cell, true);
        }
        // 调用过程中才创建的内部函数仍可能写入祖先闭包的静态变量。
        for (var child : code.children) {
            var inherited = new Upvalue[child.upvalues()];
            for (int i = 0; i < inherited.length; ++i) {
                var info = child.getUpvalue(i);
                if (!info.fromLocal()) inherited[i] = captures[info.index()];
            }
            scanWrites(child, inherited);
        }
    }
}

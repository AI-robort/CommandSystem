package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.squiddev.cobalt.*;
import org.squiddev.cobalt.debug.Upvalue;
import java.util.*;

/** 仅用于短静态操作。逐个保存已独占的对象，回滚时原位恢复，保留表别名和环。 */
final class StaticUndo {
    private final LuaState state;
    private final IdentityHashMap<Upvalue, LuaValue> cells = new IdentityHashMap<>();
    private record TableImage(LuaTable table, LuaTable meta, List<Varargs> pairs) {}
    private final List<TableImage> tables = new ArrayList<>();

    StaticUndo(LuaState state, StaticAccess access) throws LuaError {
        this.state = state;
        for (var entry : access.writes.entrySet()) {
            if (!entry.getValue()) continue;
            if (entry.getKey() instanceof Upvalue cell) {
                cells.put(cell, cell.getValue());
            } else if (entry.getKey() instanceof LuaTable table) {
                var pairs = new ArrayList<Varargs>();
                LuaValue key = Constants.NIL;
                while (true) {
                    var pair = table.next(key);
                    key = pair.first();
                    if (key.isNil()) break;
                    pairs.add(pair);
                }
                tables.add(new TableImage(table, table.getMetatable(state), pairs));
            }
        }
    }

    void restore() throws LuaError {
        cells.forEach(Upvalue::setValue);
        for (var image : tables) {
            LuaTable table = image.table();
            table.setMetatable(state, image.meta());
            var keys = new ArrayList<LuaValue>();
            LuaValue k = Constants.NIL;
            while (!(k = table.next(k).first()).isNil()) keys.add(k);
            for (var key : keys) table.rawset(key, Constants.NIL);
            for (var pair : image.pairs()) table.rawset(pair.first(), pair.arg(2));
        }
    }
}

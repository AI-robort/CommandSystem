package org.blackhuhu.commandsystem.subsystem.lua;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.database.bridge.ChangeSignal;
import org.squiddev.cobalt.*;
import org.squiddev.cobalt.debug.Upvalue;
import java.util.*;

/** 仅用于短静态操作。逐个保存已独占的对象，回滚时原位恢复，保留表别名和环。 */
final class StaticUndo {
    /** 账号内按闭包单元和表身份订阅。只在共享操作锁内访问，不保活旧代码页。 */
    static final class Readers {
        private final Map<Object, ChangeSignal> signals = new WeakHashMap<>();

        void subscribe(LuaState state, Set<Upvalue> cells, DirtyMarkTransfer mark) throws LuaError {
            var pending = new ArrayDeque<LuaTable>();
            for (var cell : cells) {
                signals.computeIfAbsent(cell, key -> new ChangeSignal()).watch(mark);
                if (cell.getValue() instanceof LuaTable table) pending.push(table);
            }
            if (pending.isEmpty()) return;
            var visited = Collections.newSetFromMap(new IdentityHashMap<LuaTable, Boolean>());
            while (!pending.isEmpty()) {
                var table = pending.pop();
                if (!visited.add(table) || LuaKernelImpl.readOnlyCapability(table)) continue;
                signals.computeIfAbsent(table, key -> new ChangeSignal()).watch(mark);
                var meta = table.getMetatable(state);
                if (meta != null) pending.push(meta);
                LuaValue key = Constants.NIL;
                while (true) {
                    var pair = table.next(key);
                    key = pair.first();
                    if (key.isNil()) break;
                    if (pair.arg(2) instanceof LuaTable child) pending.push(child);
                }
            }
        }
    }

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

    /** 沿用回滚快照比较提交的改动。通知在退出 VM 共享锁之后投递。 */
    void changed(Readers readers, List<Runnable> notifications) {
        if (readers.signals.isEmpty()) return;
        cells.forEach((cell, before) -> {
            var signal = readers.signals.get(cell);
            if (signal != null && !before.equals(cell.getValue())) notifications.add(signal.advance());
        });
        for (var image : tables) {
            var signal = readers.signals.get(image.table);
            if (signal == null) continue;
            if (image.meta != image.table.getMetatable(state) || image.table.size() != image.pairs.size()
                    || image.pairs.stream().anyMatch(pair -> !pair.arg(2).equals(image.table.rawget(pair.first()))))
                notifications.add(signal.advance());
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

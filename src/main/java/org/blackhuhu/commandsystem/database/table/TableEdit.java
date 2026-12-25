package org.blackhuhu.commandsystem.database.table;

import org.blackhuhu.commandsystem.database.table.TableState.Slot;
import org.blackhuhu.commandsystem.database.table.TableState.Value;
import org.blackhuhu.commandsystem.api.database.table.DataNode;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** 单次加载、更新或授权调用的暂存区。只有版本和权限仍然有效，才一起发布本次变更。 */
final class TableEdit {
    private final TableState state;
    private final BooleanSupplier valid;
    private final Map<Slot, Value> original = new LinkedHashMap<>();
    private final Map<Slot, Value> writes = new LinkedHashMap<>();
    private final Set<List<String>> removals = new LinkedHashSet<>();
    private final Set<List<String>> touched = new LinkedHashSet<>();
    private boolean writable;
    private boolean ended;
    private volatile boolean published;

    TableEdit(TableState state, BooleanSupplier valid, boolean writable) {
        this.state = state;
        this.valid = valid;
        this.writable = writable;
    }

    /** 生命周期回调可以把 node::put 交给本账号的常驻任务，提交成功后转为原分支的长期入口。 */
    static void initialize(TableState state, Slot slot, BooleanSupplier valid, Consumer<DataNode> action) {
        initialize(state, slot, valid, false, action);
    }

    static void initialize(TableState state, Slot slot, BooleanSupplier valid, boolean update, Consumer<DataNode> action) {
        var edit = new TableEdit(state, valid, true);
        try {
            action.accept(new AccountNode(state, slot, edit, valid));
            if (update) edit.touch(slot.path);
            edit.commit(true);
        } finally {
            if (!edit.published) edit.discard();
        }
    }

    boolean published() { return published; }
    void enableWrites() { synchronized (state) { writable = true; } }
    void discard() { synchronized (state) { ended = true; } }

    private void require(boolean write) {
        if (ended || !valid.getAsBoolean()) throw new IllegalStateException("本次数据访问已失效");
        if (write && !writable) throw new IllegalStateException("异步准备阶段不能提交数据");
    }

    boolean removed(List<String> path) {
        return removals.stream().anyMatch(root -> TableState.under(path, root));
    }

    Value read(Slot slot) {
        if (published) {
            state.require(slot);
            return slot.value;
        }
        require(false);
        state.require(slot);
        if (removed(slot.path)) throw new IllegalStateException("节点已移除");
        var first = original.computeIfAbsent(slot, s -> s.value);
        return writes.getOrDefault(slot, first);
    }

    void write(Slot slot, Value value) {
        require(true);
        var before = read(slot);
        if (slot.path.equals(AccountPack.PATH) && before.snapshot().data() != value.snapshot().data())
            throw new IllegalStateException("账号的控制包不可修改");
        writes.put(slot, value);
    }

    void remove(List<String> path) {
        require(true);
        if (TableState.under(AccountPack.PATH, path) && state.slots.containsKey(AccountPack.PATH))
            throw new IllegalStateException("账号的控制包不可删除");
        for (var slot : state.slots.values()) {
            if (TableState.under(slot.path, path)) {
                if (slot.calls != 0 || slot.ready != null && !slot.ready.isDone())
                    throw new IllegalStateException("下级节点正在使用");
                original.putIfAbsent(slot, slot.value);
                writes.remove(slot);
            }
        }
        removals.add(path);
    }

    void touch(List<String> path) {
        synchronized (state) {
            require(true);
            touched.add(path);
        }
    }

    boolean modified() { return !writes.isEmpty() || !removals.isEmpty() || !touched.isEmpty(); }

    void commit() { commit(false); }

    private void commit(boolean publish) {
        Runnable notify;
        synchronized (state) {
            require(false);
            ended = true;
            for (var entry : original.entrySet()) {
                var slot = entry.getKey();
                state.require(slot);
                if (slot.value != entry.getValue()) throw new IllegalStateException("数据版本已变化 " + slot.path);
            }
            if (!modified()) {
                original.clear();
                published = publish;
                return;
            }
            // 运行态和已提交的可恢复数据分别置脏。只改 putLocal 时无须保存世界。
            boolean persistent = writes.entrySet().stream().anyMatch(e ->
                    e.getKey().value.snapshot() != e.getValue().snapshot());
            if (!removals.isEmpty()) {
                for (var slot : state.slots.values()) {
                    if (!removed(slot.path)) continue;
                    if (!original.containsKey(slot) || slot.calls != 0 || slot.ready != null && !slot.ready.isDone())
                        throw new IllegalStateException("移除的分支已变化");
                    if (!slot.value.snapshot().empty()) persistent = true;
                }
                state.slots.keySet().removeIf(this::removed);
            }
            var paths = new LinkedHashSet<>(removals);
            paths.addAll(touched);
            writes.forEach((slot, value) -> {
                slot.value = value;
                paths.add(slot.path);
            });
            if (persistent) state.changed.run();
            notify = state.advance(paths);
            if (publish) {
                original.clear();
                writes.clear();
                removals.clear();
                touched.clear();
                published = true;
            }
        }
        notify.run();
    }
}

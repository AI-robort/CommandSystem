package org.blackhuhu.commandsystem.database.table;

import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.database.table.TableState.Slot;
import org.blackhuhu.commandsystem.database.table.TableState.Value;
import org.blackhuhu.commandsystem.util.data_object.codec.SnapshotCodec;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/** 节点引用固定在原表、原分支及本次授权上。同名节点删除重建后不复活。 */
final class AccountNode implements DataNode {
    final TableState state;
    final Slot slot;
    private final TableEdit edit;
    private final BooleanSupplier valid;

    AccountNode(TableState state, Slot slot, TableEdit edit, BooleanSupplier valid) {
        this.state = state;
        this.slot = slot;
        this.edit = edit;
        this.valid = valid;
    }

    private Value value() {
        synchronized (state) {
            if (!valid.getAsBoolean()) throw new IllegalStateException("节点绑定已失效");
            state.require(slot);
            return edit == null ? slot.value : edit.read(slot);
        }
    }

    boolean live() {
        try { value(); return true; }
        catch (IllegalStateException expired) { return false; }
    }

    @Override public String key() { value(); return slot.path.getLast(); }
    @Override public UUID getAccount() { value(); return state.account; }
    @Override public boolean isSystem() { value(); return state.system; }
    @Override public boolean hasWorld() { value(); return state.account != null; }

    @Override public Optional<ValueContainer> local(String key) {
        return Optional.ofNullable(value().locals().get(key));
    }

    @Override public void putLocal(String key, Object object) {
        if (edit == null || edit.published()) throw new IllegalStateException("运行态写入需要生命周期回调或已授权的提交");
        ValueContainer field = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of(key, object))
                .get(key).orElseThrow();
        change(old -> {
            var copy = new LinkedHashMap<>(old.locals());
            copy.put(key, field);
            return new Value(old.snapshot(), Map.copyOf(copy));
        });
    }

    @Override public Optional<DataObject> get() {
        return decode(value().snapshot().data());
    }

    @Override public void put(DataObject data) {
        byte[] encoded = encode(data);
        change(old -> new Value(new NodeSnapshot(encoded, old.snapshot().configs()), old.locals()));
    }

    @Override public Optional<DataObject> getConfig(String file) {
        return decode(value().snapshot().configs().get(configKey(file)));
    }

    @Override public void putConfig(String file, DataObject data) {
        String name = configKey(file);
        byte[] encoded = encode(data);
        change(old -> {
            var configs = new LinkedHashMap<>(old.snapshot().configs());
            configs.put(name, encoded);
            return new Value(new NodeSnapshot(old.snapshot().data(), configs), old.locals());
        });
    }

    private static String configKey(String file) {
        if (file.indexOf(':') >= 0 || file.indexOf('\\') >= 0 || file.indexOf('\0') >= 0)
            throw new IllegalArgumentException("无效的配置键");
        for (var part : file.split("/", -1)) {
            if (part.isBlank() || part.equals(".") || part.equals("..")) throw new IllegalArgumentException("无效的配置键");
        }
        return file;
    }

    private static Optional<DataObject> decode(byte[] bytes) {
        return bytes == null ? Optional.empty() : Optional.of(SnapshotCodec.decode(bytes));
    }

    private static byte[] encode(DataObject data) {
        var bytes = SnapshotCodec.encode(data);
        if (bytes == null) throw new IllegalArgumentException("账号快照含不可保存的字段");
        return bytes;
    }

    private void change(UnaryOperator<Value> action) {
        apply(tx -> tx.write(slot, action.apply(tx.read(slot))));
    }

    private void apply(Consumer<TableEdit> action) {
        TableEdit tx;
        synchronized (state) {
            value();
            tx = edit == null || edit.published() ? new TableEdit(state, valid, true) : edit;
            action.accept(tx);
        }
        if (tx != edit) tx.commit();
    }

    @Override public DataNode child(String key) {
        synchronized (state) {
            value();
            var path = TableState.child(slot.path, key);
            if (edit != null && edit.removed(path)) throw new IllegalStateException("节点已移除");
            return new AccountNode(state, state.slot(path), edit, valid);
        }
    }

    @Override public Set<String> childKeys() {
        synchronized (state) {
            value();
            var result = new LinkedHashSet<String>();
            for (var child : state.slots.values()) {
                if (child.path.size() <= slot.path.size() || !TableState.under(child.path, slot.path)
                        || edit != null && edit.removed(child.path)) continue;
                if (!(edit == null ? child.value : edit.read(child)).snapshot().empty())
                    result.add(child.path.get(slot.path.size()));
            }
            return Set.copyOf(result);
        }
    }

    @Override public void remove(String key) {
        apply(tx -> tx.remove(TableState.child(slot.path, key)));
    }
}

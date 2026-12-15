package org.blackhuhu.commandsystem.auto_register.database;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.*;
import org.blackhuhu.commandsystem.api.gui_vm.*;
import org.blackhuhu.commandsystem.api.sub_system.html.HtmlRegistry;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;

import java.util.*;
import org.blackhuhu.commandsystem.util.data_object.DataObjectContents;

/** 编号用于定位，原始上下文用于校验归属。通知在锁外发送。 */
@Version("1.0.0")
@RegisterDatabase(key = HtmlRegistry.KEY, side = Side.CLIENT)
public final class HtmlLayerStore implements RenderLayerStore {
    private final class Entry implements Runnable {
        final RenderContext owner;
        final DataObject data;
        final Set<DirtyMarkTransfer> listeners;

        Entry(RenderContext owner, DataObject data, Set<DirtyMarkTransfer> listeners) {
            this.owner = owner;
            this.data = data;
            this.listeners = listeners;
            DataObjectContents.observe(data, this);
        }

        @Override public void run() {
            List<DirtyMarkTransfer> targets;
            synchronized (HtmlLayerStore.this) {
                if (records.get(owner.guiVmId()) != this) return;
                targets = List.copyOf(listeners);
            }
            targets.forEach(DirtyMarkTransfer::markDirty);
        }
    }
    private final Map<Integer,Entry> records = new HashMap<>();

    @Override public synchronized void attach(RenderContext context, DataObject initial) {
        var entry = new Entry(context, Objects.requireNonNull(initial), Collections.newSetFromMap(new WeakHashMap<>()));
        if (records.putIfAbsent(context.guiVmId(), entry) != null) throw new IllegalStateException("HTML 层已绑定");
    }
    private Entry current(RenderContext context) {
        if (context == null || !context.isOpen() || !context.hasLayer(HtmlRegistry.KEY)) return null;
        var entry = records.get(context.guiVmId());
        return entry != null && entry.owner == context ? entry : null;
    }
    @Override public synchronized Optional<DataObject> read(RenderContext context, DirtyMarkTransfer dirty) {
        var entry = current(context);
        if (entry == null) return Optional.empty();
        if (dirty != null) entry.listeners.add(dirty);
        return Optional.of(entry.data);
    }
    @Override public boolean submit(RenderContext context, DataObject data) {
        List<DirtyMarkTransfer> listeners;
        synchronized (this) {
            var entry = current(context);
            if (entry == null) return false;
            if (entry.data == data) return true;
            records.put(context.guiVmId(), new Entry(context, Objects.requireNonNull(data), entry.listeners));
            if (entry.data.values().equals(data.values())) return true;
            listeners = List.copyOf(entry.listeners);
        }
        listeners.forEach(DirtyMarkTransfer::markDirty);
        return true;
    }
    @Override public synchronized void detach(RenderContext context) {
        records.computeIfPresent(context.guiVmId(), (id, entry) -> entry.owner == context ? null : entry);
    }
    @Override public synchronized void saveOnRelease() { records.clear(); }
    @Override public void init(DataObject initial) {}
    @Override public boolean has(String key, Class<?> type, Class<?>... also) { return false; }
    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... also) { return Optional.empty(); }
    @Override public boolean release(String key) { return false; }
}

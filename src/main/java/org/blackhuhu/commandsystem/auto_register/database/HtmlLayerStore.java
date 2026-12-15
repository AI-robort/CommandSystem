package org.blackhuhu.commandsystem.auto_register.database;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.command.CommandFrame;
import org.blackhuhu.commandsystem.api.database.bridge.DataHandle;
import org.blackhuhu.commandsystem.api.database.bridge.RegisterDataHandle;
import org.blackhuhu.commandsystem.subsystem.database.bridge.BridgeFrames;
import org.blackhuhu.commandsystem.subsystem.database.bridge.BridgeValue;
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
        final BridgeValue value;
        private Runnable observer;
        final Set<DirtyMarkTransfer> listeners;

        Entry(RenderContext owner, DataObject data, Set<DirtyMarkTransfer> listeners) {
            this.owner = owner;
            this.listeners = listeners;
            value = new BridgeValue(data, this::observe, this);
            observe(data);
        }

        private void observe(DataObject data) {
            observer = () -> {
                if (value.committed() == data) run();
            };
            DataObjectContents.observe(data, observer);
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

    /** 仅授权原页面。page 桥只交付本页数据，submit 桥在根帧提交后替换该页。 */
    @RegisterDataHandle(key = "page")
    private synchronized DataHandle page(CommandFrame frame, DataObject request) {
        if (!request.values().isEmpty()) throw new IllegalArgumentException("页面由调用来源确定");
        var context = BridgeFrames.gui(frame);
        var entry = current(context);
        if (entry == null) throw new SecurityException("界面未装入 HTML 层");
        return frame.database().handle()
                .bind("data", request, (args, dirty) -> {
                    if (!args.values().isEmpty()) throw new IllegalArgumentException("读取页面无需参数");
                    synchronized (HtmlLayerStore.this) {
                        if (current(context) != entry) throw new SecurityException("界面已更换");
                        if (dirty != null) entry.listeners.add(dirty);
                        return entry.value.get();
                    }
                })
                .bind("submit", request, data -> {
                    if (current(context) != entry) throw new SecurityException("界面已更换");
                    if (!DataObjectContents.same(entry.value.get(), data)) entry.value.set(data);
                    return data;
                }).build();
    }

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
        return Optional.of(entry.value.committed());
    }
    @Override public boolean submit(RenderContext context, DataObject data) {
        List<DirtyMarkTransfer> listeners;
        synchronized (this) {
            var entry = current(context);
            if (entry == null) return false;
            var old = entry.value.committed();
            if (old == data) return true;
            records.put(context.guiVmId(), new Entry(context, Objects.requireNonNull(data), entry.listeners));
            if (old.values().equals(data.values())) return true;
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

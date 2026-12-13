package org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree;

import net.minecraft.resources.ResourceLocation;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.sub_system.html.file.component.ClientRenderData;

import java.util.*;

/** 每个组件一个来源。界面关闭或移除组件时撤回该来源的请求。 */
final class DisplayRequests implements ClientRenderData {
    private final RenderContext context;
    private final Set<Writer> sources = new LinkedHashSet<>();
    private boolean closed;

    DisplayRequests(RenderContext context) { this.context = context; }
    @Override public int guiVmId() { return context.guiVmId(); }

    private void check() {
        if (closed || !context.isOpen()) throw new IllegalStateException("界面显示请求已失效");
    }

    private record Frame(int guiVmId, Map<ResourceLocation,List<DataObject>> requests) implements Snapshot {}

    @Override public synchronized Snapshot snapshot() {
        check();
        var result = new LinkedHashMap<ResourceLocation,List<DataObject>>();
        for (var writer : sources) writer.values.forEach((key, value) ->
                result.computeIfAbsent(key, ignored -> new ArrayList<>()).add(value));
        result.replaceAll((key, values) -> List.copyOf(values));
        return new Frame(guiVmId(), Collections.unmodifiableMap(result));
    }

    @Override public synchronized Source openSource() {
        check();
        var writer = new Writer();
        sources.add(writer);
        return writer;
    }
    @Override public synchronized void close() {
        closed = true;
        sources.forEach(writer -> writer.values.clear());
        sources.clear();
    }

    private final class Writer implements Source {
        private final Map<ResourceLocation,DataObject> values = new LinkedHashMap<>();
        @Override public int guiVmId() { return DisplayRequests.this.guiVmId(); }
        private void validate() {
            check();
            if (!sources.contains(this)) throw new IllegalStateException("显示请求来源已释放");
        }
        @Override public void replace(ResourceLocation id, DataObject data) {
            synchronized (DisplayRequests.this) {
                validate();
                values.put(Objects.requireNonNull(id), Objects.requireNonNull(data));
            }
        }
        @Override public void remove(ResourceLocation id) {
            synchronized (DisplayRequests.this) {
                validate();
                values.remove(Objects.requireNonNull(id));
            }
        }
        @Override public void close() {
            synchronized (DisplayRequests.this) {
                sources.remove(this);
                values.clear();
            }
        }
    }
}

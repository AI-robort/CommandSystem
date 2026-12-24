package org.blackhuhu.commandsystem.subsystem.html.tree;

import org.blackhuhu.commandsystem.api.gui_vm.OperationFrame;
import org.blackhuhu.commandsystem.api.subsystem.html.file.FileNode;
import org.blackhuhu.commandsystem.api.subsystem.html.lua.LuaEmbedding;
import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderArea;
import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderFunction;
import org.blackhuhu.commandsystem.api.subsystem.html.render.VirtualNode;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.HtmlComponent;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.LayoutMethod;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SequencedMap;

/** 一次发布的虚拟节点。几何和父子关系只属于本版，未变的编译结果可以跨版本共享。 */
class PageNode extends NodeData implements VirtualNode {
    final CompiledNode compiled;
    final PageNode parent;
    final int measured;
    final RenderArea window;
    final RenderArea content;
    final RenderArea contentClip;
    private final RenderArea area;
    private final RenderArea screen;
    private final RenderArea visible;
    private final List<VirtualNode> children;

    PageNode(LayoutFrame.Box box, PageNode parent, RenderArea clip, List<PageNode> order) {
        super(box.compiled.data().fields, box.compiled.data().getStates());
        compiled = box.compiled;
        this.parent = parent;
        measured = box.measured;
        area = box.getArea();
        screen = parent == null ? area : translate(area, parent.content);
        window = box.window();
        content = translate(window, screen);
        visible = intersect(screen, clip);
        contentClip = intersect(content, visible);
        order.add(this);
        children = box.children.stream().<VirtualNode>map(child -> new PageNode(child, this, contentClip, order)).toList();
    }

    private static RenderArea translate(RenderArea local, RenderArea origin) {
        int x = Math.addExact(origin.x(), local.x()), y = Math.addExact(origin.y(), local.y());
        Math.addExact(x, local.w());
        Math.addExact(y, local.h());
        return new RenderArea(x, y, local.w(), local.h());
    }

    private static RenderArea intersect(RenderArea area, RenderArea clip) {
        int x = Math.max(area.x(), clip.x()), y = Math.max(area.y(), clip.y());
        long right = Math.min((long) area.x() + area.w(), (long) clip.x() + clip.w());
        long bottom = Math.min((long) area.y() + area.h(), (long) clip.y() + clip.h());
        return new RenderArea(x, y, (int) Math.max(0, right - x), (int) Math.max(0, bottom - y));
    }

    private PageNode(PageNode source, DataObject data) {
        super(data, source.getStates());
        compiled = source.compiled;
        parent = source.parent;
        measured = source.measured;
        area = source.area;
        screen = source.screen;
        window = source.window;
        content = source.content;
        contentClip = source.contentClip;
        visible = source.visible;
        children = source.children;
    }

    @Override public long getInstanceId() { return compiled.id(); }
    @Override public FileNode getFileNode() { return compiled.file(); }
    @Override public Optional<VirtualNode> getParent() { return Optional.ofNullable(parent); }
    @Override public List<VirtualNode> children() { return children; }
    @Override public RenderArea getArea() { return area; }
    @Override public RenderArea getScreenArea() { return screen; }
    @Override public RenderArea getVisibleArea() { return visible; }
    @Override public List<RenderFunction> getRenderMethods() { return compiled.renders(); }
    @Override public List<RenderFunction> getActiveRenderMethods() {
        return compiled.renders() == compiled.file().getRenderMethods() ? List.of() : compiled.renders();
    }
    @Override public SequencedMap<String, LayoutMethod> getLayoutMethods() { return compiled.layouts(); }
    @Override public Map<String, LayoutMethod> getActiveLayoutMethods() {
        return compiled.layouts().equals(compiled.file().getLayoutMethods()) ? Map.of() : compiled.layouts();
    }

    @Override public Map<String, LuaEmbedding> getOperations() {
        return compiled.bindings() == null ? Map.of() : compiled.bindings().events;
    }
    @Override public List<Timer> getTimers() { return List.of(); }
    @Override public List<Condition> getConditions() { return List.of(); }
    @Override public boolean triggerOperation(OperationFrame frame) {
        var method = getOperations().get(frame.getKey());
        if (method == null || !compiled.bindings().active()) return false;
        var data = frame.getData();
        method.call(data == null ? new org.blackhuhu.commandsystem.util.data_object.DataObject() : data);
        return true;
    }
    @Override public void triggerTime(long tick) {}
    @Override public void triggerConditions() {}

    /** 仅在组件操作回调中可写。把已排队的修改合入工作副本，连续操作可以读取上一次写入。 */
    static final class Edit extends PageNode implements HtmlComponent.OperationNode {
        private final Map<String, ValueContainer> before;
        private boolean open = true;

        Edit(PageNode source, DataObject pending) {
            super(source, source.copy());
            if (pending != null && pending != compiled.edits()) fields.put(pending.copy().values());
            before = new HashMap<>(fields.copy().values());
        }

        private void requireOpen() {
            if (!open) throw new IllegalStateException("本次 HTML 操作已结束");
        }

        @Override public void put(String key, Object value) { requireOpen(); fields.put(key, value); }
        @Override public void put(Map<String, ?> values) { requireOpen(); fields.put(values); }

        DataObject finish(DataObject pending) {
            open = false;
            var delta = new LinkedHashMap<String, ValueContainer>();
            fields.values().forEach((key, value) -> {
                if (!NodeData.same(value, before.get(key))) delta.put(key, value);
            });
            if (delta.isEmpty()) return pending;
            var result = pending == null ? new org.blackhuhu.commandsystem.util.data_object.DataObject() : pending.copy();
            result.put(delta);
            return NodeData.snapshot(result);
        }

        void invalidate() { open = false; }
    }
}

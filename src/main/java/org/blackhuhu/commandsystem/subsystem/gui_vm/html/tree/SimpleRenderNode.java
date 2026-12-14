package org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree;

import org.blackhuhu.commandsystem.api.sub_system.html.file.component.ClientRenderData;
import org.blackhuhu.commandsystem.api.sub_system.html.file.component.Component;
import org.blackhuhu.commandsystem.api.sub_system.html.file.scope.*;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiActionHandler;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiKeyTarget;
import org.blackhuhu.commandsystem.api.gui_vm.input.SampleSource;
import org.blackhuhu.commandsystem.subsystem.gui_vm.input.GuiActions;
import org.blackhuhu.commandsystem.api.sub_system.html.register.HtmlRegister.Domain;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.*;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.*;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.data.NodeWatch;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.data.ValueSource;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.event.EventMethod;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.page.HtmlLua;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.render.*;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.update.ReloadLevel;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.auto_register.html.BasicRenders;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.Publication;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.css.SimpleCssIdentity;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.layout.SimpleLayoutEngine;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree.render.*;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

final class SimpleRenderNode implements RenderNode.Draft, SimpleLayoutEngine.Target, GuiKeyTarget {
    static final class Token implements RenderNode.Identity {
        private static final AtomicLong NEXT = new AtomicLong();
        final long number = NEXT.incrementAndGet();
    }
    private static final class Instance implements AutoCloseable {
        final Component.Instance component;
        final Map<String, GuiActionHandler> actions;
        private final ClientRenderData.Source source;
        Instance(Component definition, HtmlPageImpl page) {
            if (definition instanceof Component.Stateful stateful) {
                source = null;
                component = Objects.requireNonNull(stateful.instantiate(page.context));
            } else {
                source = page.openSource();
                try { component = Objects.requireNonNull(definition.instantiate(source)); }
                catch (RuntimeException | Error failure) {
                    source.close();
                    throw failure;
                }
            }
            try { actions = GuiActions.bind(component); }
            catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }
        @Override public void close() {
            try { component.close(); }
            finally { if (source != null) source.close(); }
        }
    }

    record Value(String value, Map<String,String> style, RenderArea window, RenderArea canvas,
                 Stamp stamp, Object payload) implements ValueSource.Snapshot {
        public String property(String key) { return style.get(key); }
        public ValueSource.Snapshot snapshot() { return this; }
    }
    private record Handler(HtmlLua owner, LuaEventSource event, Map<String, String> fields, Stamp stamp)
            implements EventMethod {
        @Override public String getData(String key) { return fields.get(key); }
        @Override public boolean invoke(Map<String, Object> args) {
            owner.call(event, args);
            return true;
        }
    }

    int position;
    int inheritedMask;
    final Token token;
    private final Instance instance;
    final SimpleRenderRoot root;
    final SimpleCssIdentity identity;
    CompiledTree.Node declaration;
    final RenderBox parent;
    List<RenderNode> nodes = List.of();
    List<SimpleRenderRoot> scopes = List.of();
    List<RenderBox> boxes = List.of();
    private Set<NodeState> states = Set.of();
    private Map<String,String> resolved = Map.of();
    private Map<String,String> values = Map.of();
    List<NodeWatch> watchers = List.of();
    Map<String,ReloadLevel> dependencies = Map.of();
    Set<BindingIndex.Field> inputs = Set.of();
    private Map<String,ValueSource.Snapshot> data = Map.of();
    private List<RenderSlot> slots = List.of();
    private Map<String,EventMethod> events = Map.of();
    private RenderArea frame, window, canvas;
    // ChildBoxes.window 与 frame 同属父画布。绘制槽拿到的 area 已包含 frame 的位置。
    private RenderArea slotWindow;
    // 叶节点的文字平面独立于子盒画布。仅在文字超过可见高度并允许滚动时存在。
    private RenderArea textCanvas;
    private Stamp layoutStamp;

    SimpleRenderNode(SimpleRenderRoot root, RenderBox parent, CompiledTree.Node declaration,
                     SimpleRenderNode previous, HtmlPageImpl page) {
        this.root = root;
        this.parent = parent;
        this.declaration = declaration;
        token = previous == null ? new Token() : previous.token;
        instance = previous == null ? new Instance(declaration.component(), page) : previous.instance;
        if (previous == null) root.version.acquired.add(instance);
        root.version.links(token);
        root.version.nodes.put(token, this);
        root.hosts.put(declaration, this);
        var key = declaration.matchKey();
        identity = new SimpleCssIdentity(key.tag(), key.id(), key.classes(), root.version.gate);
        if (previous != null) copy(previous);
    }

    void copy(SimpleRenderNode source) {
        if (declaration != source.declaration) {
            root.hosts.remove(declaration);
            declaration = source.declaration;
            root.hosts.put(declaration, this);
        }
        position = source.position;
        inheritedMask = source.inheritedMask;
        states = source.states;
        resolved = source.resolved;
        values = source.values;
        data = source.data;
        slots = source.slots;
        events = source.events;
        frame = source.frame;
        window = source.window;
        slotWindow = source.slotWindow;
        textCanvas = source.textCanvas;
        canvas = source.canvas;
        layoutStamp = source.layoutStamp;
        watchers = source.watchers;
        identity.inherit(source.identity);
        root.version.index.bind(this, source.dependencies);
    }

    void copyLinks(SimpleRenderNode source) {
        var version = root.version;
        nodes = version.children(source.nodes);
        scopes = source.scopes.stream().map(version::mirror).toList();
        reconnect();
    }

    void reconnect() {
        boxes = scopes.isEmpty() ? List.copyOf(nodes) : scopes.stream().map(SimpleRenderRoot::box).toList();
        identity.replaceChildren(nodes.stream().map(n -> ((SimpleRenderNode)n).identity).toList());
    }

    List<Integer> path() {
        var path = new ArrayList<Integer>();
        for (SimpleRenderNode current = this; current != null; current = current.parent instanceof SimpleRenderNode p ? p : null)
            path.add(current.position);
        return path.reversed();
    }

    void remove() {
        var generation = root.version;
        generation.links(token);
        generation.index.remove(this);
        generation.nodes.remove(token);
        root.hosts.remove(declaration, this);
        root.boundaries.remove(this);
        generation.dropped.add(instance);
        generation.dropped.addAll(watchers);
        for (var node : nodes) ((SimpleRenderNode) node).remove();
        for (var scope : scopes) scope.remove();
    }

    boolean sync(SimpleRenderNode previous, boolean requested, float tick) {
        root.version.touch(token);
        root.version.visits++;
        var input = HtmlBindings.resolve(this);
        root.version.index.track(this);
        boolean sameInput = previous != null && resolved.equals(input);
        boolean sameEvents = previous != null && previous.root.lua() == root.lua()
                && previous.declaration.events().equals(declaration.events()) && previous.attrs().equals(attrs());
        if (sameInput && !requested && sameEvents && previous.states == states) {
            events = previous.events;
            return false;
        }
        declaration.component().tick(this, tick);
        if (!sameInput) resolved = Map.copyOf(input);
        var next = instance.component.values(resolved);
        boolean resize = previous == null;
        if (previous == null || !values.equals(next)) {
            var keys = new HashSet<>(values.keySet());
            keys.addAll(next.keySet());
            for (var key : keys) if (!Objects.equals(values.get(key), next.get(key))) {
                resize |= switch (key) {
                    case "background", "background-color", "border-color", "border-width", "color", "text-align", "pointer-events" -> false;
                    default -> true;
                };
            }
            values = Map.copyOf(next);
            refreshSlots();
        } else if (requested && slots.stream().anyMatch(slot -> instance.component.source(slot.key()) != null)) {
            refreshSlots();
            resize = true;
        }
        var handlers = new LinkedHashMap<>(declaration.component().defaultEvents(attrs()));
        declaration.events().forEach((key,event) -> handlers.put(key, new Handler(root.lua(), event, values, root.templateStamp())));
        events = Map.copyOf(instance.component.events(Collections.unmodifiableMap(handlers)));
        return resize;
    }

    private void refreshSlots() {
        var registry = root.registry;
        var sources = new LinkedHashMap<String,ValueSource.Snapshot>();
        var next = new ArrayList<RenderSlot>();
        for (var entry : values.entrySet()) {
            String key = entry.getKey();
            if (!registry.contains(Domain.CSS, key)) continue;
            var pass = registry.buildRenderPass(key, entry.getValue());
            if (pass != null) {
                add(next, sources, new SimpleSlotDraft(key, "css-pass"), pass, pass.priority());
            } else if (registry.contains(Domain.RENDER, key)) {
                add(next, sources, new SimpleSlotDraft(key, key), null, registry.registration(Domain.RENDER, key).order());
            }
        }
        SlotDraft draft = declaration.component().renderFactory(values);
        if (draft != null) {
            var info = registry.registration(Domain.RENDER, draft.renderKey());
            if (info == null) throw new IllegalArgumentException("未注册绘制方法 " + draft.renderKey());
            add(next, sources, draft, null, info.order());
        }
        for (var entry : values.entrySet()) {
            String key = entry.getKey();
            if (sources.containsKey(key)) continue;
            var old = data.get(key);
            sources.put(key, old != null && Objects.equals(old.value(), entry.getValue()) ? old :
                    new Value(entry.getValue(), Map.of(), null, null, Publication.revision(), null));
        }
        data = Map.copyOf(sources);
        slots = SimpleRenderSlot.ordered(next);
    }

    private void add(List<RenderSlot> next, Map<String,ValueSource.Snapshot> sources, SlotDraft draft, Object payload, int order) {
        var method = Objects.requireNonNull(root.registry.render(draft.renderKey()), draft.renderKey());
        String key = draft.key();
        var source = instance.component.source(key);
        var plane = slotCanvas(method);
        ValueSource.Snapshot snapshot = source != null ? source.snapshot()
                : new Value(values.getOrDefault(key, ""), values, slotWindow, plane, Publication.revision(), payload);
        if (source == null && data.get(key) instanceof Value old && Objects.equals(old.window(), slotWindow)
                && Objects.equals(old.canvas(), plane) && Objects.equals(old.value(), snapshot.value())
                && (old.style().equals(values) || method instanceof BasicRenders.Background
                || method instanceof BasicRenders.Border && Objects.equals(old.property("border-width"), values.get("border-width")))) {
            snapshot = old;
        }
        sources.put(key, snapshot);
        for (var slot : slots) {
            if (slot.source() == snapshot && slot.method() == method && slot.key().equals(key)
                    && draft.condition().equals(slot.condition()) && order == slot.priority()) {
                next.add(slot);
                return;
            }
        }
        next.add(new SimpleRenderSlot(draft, order, method, snapshot));
    }

    private RenderArea slotCanvas(RenderMethod method) {
        return method instanceof BasicRenders.Text ? textCanvas : canvas;
    }

    @Override public RenderArea scrollArea() {
        return textCanvas == null ? canvas : textCanvas;
    }

    @Override public void scrollTo(RenderArea area) {
        root.requireWriter();
        if (area.equals(scrollArea())) return;
        root.version.touch(token);
        if (textCanvas != null) textCanvas = area;
        else canvas = area;
        positionSlots();
    }

    @Override public void layout(RenderArea frame, RenderArea window, RenderArea canvas) {
        root.requireWriter();
        layoutMeasured(frame, window, canvas, minHeight(window.w()));
    }

    @Override public void layoutMeasured(RenderArea frame, RenderArea window, RenderArea canvas, int measuredHeight) {
        root.requireWriter();
        var text = measureOverflow(window, measuredHeight);
        if (Objects.equals(this.frame, frame) && Objects.equals(this.window, window)
                && Objects.equals(this.canvas, canvas) && Objects.equals(textCanvas, text)) return;
        root.version.touch(token);
        var local = new RenderArea(Math.subtractExact(window.x(), frame.x()), Math.subtractExact(window.y(), frame.y()),
                window.w(), window.h());
        if (!local.equals(slotWindow)) slotWindow = local;
        if (!Objects.equals(this.frame, frame)) this.frame = frame;
        if (!Objects.equals(this.window, window)) this.window = window;
        if (!Objects.equals(this.canvas, canvas)) this.canvas = canvas;
        if (!Objects.equals(textCanvas, text)) textCanvas = text;
        layoutStamp = Publication.revision();
        positionSlots();
    }

    private RenderArea measureOverflow(RenderArea window, int measuredHeight) {
        if (!boxes.isEmpty() || !RenderGeometry.visible(window) || measuredHeight <= window.h()
                || !SimpleScroll.enabled(this, "overflow-y")) return null;
        for (var slot : slots) {
            if (!(slot.method() instanceof BasicRenders.Text) || !(slot.source() instanceof Value)) continue;
            // 出现竖条后，留出轨道和字间空隙，再按实际文字宽度换行。
            int width = Math.max(1, window.w() - RenderGeometry.scrollbarWidth(window) - 2);
            int height = slot.method().minHeight(width, slot.source());
            if (height <= window.h()) continue;
            int offset = textCanvas == null ? 0 : textCanvas.y();
            return new RenderArea(0, SimpleLayoutEngine.canvasOffset(height, window.h(), offset), width, height);
        }
        return null;
    }

    private void positionSlots() {
        List<RenderSlot> positioned = null;
        Map<String,ValueSource.Snapshot> snapshots = null;
        for (int i = 0; i < slots.size(); i++) {
            var slot = slots.get(i);
            if (!(slot.source() instanceof Value prior)) continue;
            var plane = slotCanvas(slot.method());
            if (Objects.equals(prior.window(), slotWindow) && Objects.equals(prior.canvas(), plane)) continue;
            if (positioned == null) {
                positioned = new ArrayList<>(slots);
                snapshots = new LinkedHashMap<>(data);
            }
            var snapshot = new Value(prior.value(), prior.style(), slotWindow, plane, Publication.revision(), prior.payload());
            snapshots.put(slot.key(), snapshot);
            positioned.set(i, new SimpleRenderSlot(new SimpleSlotDraft(slot.key(), slot.renderKey(), slot.condition()),
                    slot.priority(), slot.method(), snapshot));
        }
        if (positioned != null) {
            data = Map.copyOf(snapshots);
            slots = List.copyOf(positioned);
        }
    }

    @Override public void setStates(Set<NodeState> next) {
        root.requireWriter();
        if (next.contains(NodeState.DEFAULT)) throw new IllegalArgumentException("DEFAULT");
        if (!states.equals(next)) { root.version.touch(token); states = Set.copyOf(next); }
    }
    Component.Instance inputInstance() { return instance.component; }

    @Override public double dragThreshold() {
        return Double.parseDouble(values.getOrDefault("drag-threshold", "4"));
    }

    @Override public SampleSource sampleSource() {
        return instance.component instanceof SampleSource source ? source : null;
    }

    @Override public GuiActionHandler action(String key) {
        var bound = instance.actions.get(key);
        if (bound != null) return bound;
        if (!key.startsWith("command_system:html.")) return null;
        String event = key.substring("command_system:html.".length());
        if (switch (event) {
            case "onmouseenter", "onmouseleave", "onfocus", "onblur", "onload", "onchar", "onscroll" -> true;
            default -> false;
        }) return null;
        var handler = events.get(event);
        if (handler == null) return null;
        return frame -> ("onclick".equals(event) && !frame.isActivation()) || handler.invoke(HtmlInput.arguments(event, frame));
    }

    boolean closed() { return root.closed(); }
    @Override public int minWidth(int height) { return BasicRenders.minWidth(slots, height); }
    @Override public int minHeight(int width) { return BasicRenders.minHeight(slots, width); }
    @Override public Stamp layoutStamp() { return layoutStamp; }
    @Override public boolean layoutDirty() { return layoutStamp == null; }
    @Override public Identity identity() { return token; }
    @Override public NodeKey matchKey() { return declaration.matchKey(); }
    @Override public SimpleCssIdentity cssIdentity() { return identity; }
    @Override public Map<String,String> attrs() { return declaration.data(); }
    @Override public Set<NodeState> states() { return states; }
    @Override public List<RenderBox> children() { return boxes; }
    @Override public List<RenderNode> childNodes() { return nodes; }
    @Override public List<RenderSlot> slots() { return slots; }
    @Override public Map<String,ValueSource.Snapshot> data() { return data; }
    @Override public Map<String,EventMethod> events() { return events; }
    @Override public RenderArea frame() { return frame; }
    @Override public RenderArea window() { return window; }
    @Override public RenderArea canvas() { return canvas; }
    @Override public RenderBox parent() { return parent; }
    @Override public Map<String,String> values() { return values; }
}

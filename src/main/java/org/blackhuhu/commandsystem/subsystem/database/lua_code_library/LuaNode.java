package org.blackhuhu.commandsystem.subsystem.database.lua_code_library;

import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaInstance;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaRef;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.subsystem.backend.lua.LuaImage;
import org.blackhuhu.commandsystem.util.infrastructure.ProducerStamp;

import java.util.*;

/** 结构随版本重建。同一路径的业务值和监听保留，删除分支会唤醒原来的监听者。 */
public final class LuaNode implements LuaRef.ValueNode {
    private record Revision(long value) implements Stamp {
        @Override public boolean same(Stamp other) { return other != null && value == other.value(); }
    }

    private static final class Fields {
        final Map<String, DataValue> data = new LinkedHashMap<>();
        final Map<String, Set<DirtyMarkTransfer>> listeners = new HashMap<>();
        final ProducerStamp clock = new ProducerStamp();

        void set(String name, DataValue value) {
            if (value.equals(data.put(name, value))) return;
            clock.now();
            listeners.getOrDefault(name, Set.of()).forEach(DirtyMarkTransfer::markDirty);
        }
    }

    final LuaRefImpl owner;
    final List<String> path;
    final Fields fields;
    final boolean restored;
    private final LuaInstance instance;
    private final Stamp stamp;
    private final Map<String, LuaRef.ValueNode> children;
    private Map<String, DataValue> additions;

    LuaNode(LuaRefImpl owner, LuaImage image, List<String> path, LuaNode old, LuaRef.ValueSnapshot saved, int[] count) {
        if (++count[0] > 65536) throw new IllegalStateException("Lua 值树展开超限");
        this.owner = owner;
        this.path = path;
        instance = image.page().compiled();
        stamp = image.version().stamp();
        if (old != null && old.instance != instance) old = null;
        if (saved != null && !saved.path().equals(image.page().path())) saved = null;
        restored = saved != null || old != null && old.restored;
        if (old != null) {
            fields = old.fields;
            additions = new LinkedHashMap<>();
            image.defaults().forEach((k, v) -> { if (!fields.data.containsKey(k)) additions.put(k, v); });
        } else {
            fields = new Fields();
            fields.data.putAll(image.defaults());
            if (saved != null) fields.data.putAll(saved.values().values());
            fields.clock.now();
        }
        var nodes = new LinkedHashMap<String, LuaRef.ValueNode>();
        for (var entry : image.imports().entrySet()) {
            String alias = entry.getKey();
            var next = new ArrayList<>(path);
            next.add(alias);
            nodes.put(alias, new LuaNode(owner, entry.getValue(), List.copyOf(next),
                    old == null ? null : (LuaNode) old.children.get(alias),
                    saved == null ? null : saved.children().get(alias), count));
        }
        children = Collections.unmodifiableMap(nodes);
    }

    void migrate(LuaNode next) {
        if (next == null || fields != next.fields) {
            fields.listeners.values().forEach(group -> group.forEach(DirtyMarkTransfer::markDirty));
            fields.listeners.clear();
            children.values().forEach(child -> ((LuaNode) child).migrate(null));
        } else {
            next.additions.forEach(fields::set);
            next.additions = null;
            children.forEach((key, child) -> ((LuaNode) child).migrate((LuaNode) next.children.get(key)));
        }
    }

    LuaRef.ValueSnapshot snapshot() {
        var kids = new LinkedHashMap<String, LuaRef.ValueSnapshot>();
        children.forEach((name, child) -> kids.put(name, ((LuaNode) child).snapshot()));
        try {
            return new LuaSnapshots.Node(instance.page().path(), owner.library.objects.fromMap(fields.data), kids);
        } catch (RuntimeException failure) {
            throw new IllegalStateException("无法保存 Lua 节点 " + path, failure);
        }
    }

    public LuaNode find(List<String> aliases) {
        LuaNode node = this;
        for (String alias : aliases) {
            node = (LuaNode) node.children.get(alias);
            if (node == null) return null;
        }
        return node;
    }

    @Override public LuaRef ownerRef() { return owner; }
    @Override public LuaInstance instance() { return instance; }
    @Override public Stamp codeStamp() { return stamp; }
    @Override public Map<String, LuaRef.ValueNode> children() { return children; }
    @Override public Stamp valueStamp() { return new Revision(fields.clock.value()); }

    private void check(String key) {
        LuaSnapshots.name(key);
        if (owner.isClosed()) throw new IllegalStateException("Ref 已清理");
        if (owner.owns(this)) return;
        throw new IllegalStateException("节点已失效或不在所属 Ref 的执行边界");
    }

    @Override public DataValue read(String key) { return read(key, null); }

    @Override public DataValue read(String key, DirtyMarkTransfer dirty) {
        check(key);
        if (dirty != null) fields.listeners.computeIfAbsent(key,
                k -> Collections.newSetFromMap(new WeakHashMap<>())).add(dirty);
        DataValue value = fields.data.get(key);
        return value != null ? value : owner.library.objects.builder().putNull("nil").build().values().get("nil");
    }

    public boolean contains(String key) { check(key); return fields.data.containsKey(key); }

    @Override public void write(String key, DataValue value) {
        check(key);
        if (Objects.requireNonNull(value).equals(fields.data.get(key))) return;
        fields.set(key, value);
        owner.library.changed.run();
    }
}

package org.blackhuhu.commandsystem.subsystem.database.lua_code_library;

import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaInstance;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaRef;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.subsystem.backend.lua.LuaImage;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;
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

    // fromMap 校验结构，实际编码还会校验总字节数及延迟编码的字段。
    static void validate(DataObjectCodec codec, Map<String, DataValue> values, String location) {
        if (values.isEmpty()) return;
        try {
            values.keySet().forEach(LuaSnapshots::name);
            codec.encode(codec.fromMap(values));
        } catch (RuntimeException failure) {
            throw new IllegalStateException("Lua 字段无法存档 " + location + " / " + failure.getMessage(), failure);
        }
    }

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
            if (!additions.isEmpty()) {
                var merged = new LinkedHashMap<>(fields.data);
                merged.putAll(additions);
                validate(owner.library.objects, merged, image.page().path());
            }
        } else {
            fields = new Fields();
            fields.data.putAll(image.defaults());
            if (saved != null) {
                fields.data.putAll(saved.values().values());
                validate(owner.library.objects, fields.data, image.page().path());
            }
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
        DataValue previous = fields.data.get(key);
        if (Objects.requireNonNull(value).equals(previous)) return;
        // 同类型、未增长的标量不会改变此前已校验的结构与字节上界。容器即使等长也要重查深度和元素数。
        if (previous == null || !previous.type().equals(value.type()) || DataTypes.structural(value.type())
                || value.bytes().length > previous.bytes().length) {
            var candidate = new LinkedHashMap<>(fields.data);
            candidate.put(key, value);
            try {
                validate(owner.library.objects, candidate, instance.page().path() + " / " + key);
            } catch (IllegalStateException failure) {
                throw new IllegalArgumentException(failure.getMessage(), failure);
            }
        }
        fields.set(key, value);
        owner.library.changed.run();
    }
}

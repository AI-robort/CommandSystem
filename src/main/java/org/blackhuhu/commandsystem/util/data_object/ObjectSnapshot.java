package org.blackhuhu.commandsystem.util.data_object;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.DataValue;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** 字段顺序属于快照；复制目录时保留不可变 DataValue 的引用。 */
final class ObjectSnapshot extends VersionNode implements DataObject {
    private static final Set<String> DELTA_KEYS = Set.of("baseRevision", "targetRevision", "set", "remove");
    final DataObjectCodecImpl codec;
    private volatile UUID revision;
    private List<WeakReference<Runnable>> listeners;

    synchronized void listen(Runnable listener) {
        if (listeners == null) listeners = new ArrayList<>();
        listeners.removeIf(item -> item.get() == null);
        listeners.add(new WeakReference<>(listener));
    }

    synchronized void collect(List<Runnable> target) {
        if (listeners == null) return;
        listeners.removeIf(item -> {
            Runnable listener = item.get();
            if (listener != null) target.add(listener);
            return listener == null;
        });
    }
    private final Map<String, DataValue> values;

    ObjectSnapshot(DataObjectCodecImpl codec, UUID revision, Map<String, DataValue> values) {
        this.codec = codec;
        this.revision = revision;
        this.values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
        for (DataValue value : values.values()) {
            if (value instanceof VersionNode node) node.attach(this);
        }
    }

    @Override public UUID revision() { stamp(); return revision; }

    @Override void changed(Tick next, DataValueImpl replacement) { revision = UUID.randomUUID(); }

    @Override public void markChanged(String... paths) {
        var changed = new ArrayList<DataValueImpl>(paths.length);
        for (String path : paths) {
            if (!(required(path) instanceof DataValueImpl field)) throw new IllegalArgumentException("外部字段无法提交 " + path);
            changed.add(field);
        }
        publish(changed, null);
    }

    @Override public Baseline baseline() {
        var before = stamp();
        var versions = new LinkedHashMap<String, Long>();
        values.forEach((key, field) -> versions.put(key, field.stamp().value()));
        Baseline base = new FieldVersions(revision, versions);
        if (!before.same(stamp())) throw new java.util.ConcurrentModificationException("采集基线时数据更新");
        return base;
    }

    private record FieldVersions(UUID revision, LinkedHashMap<String, Long> versions) implements Baseline {
        @Override public DataObject diff(DataObject target) {
            if (!(target instanceof ObjectSnapshot current)) throw new IllegalArgumentException("需要本地字段表");
            return delta(current.codec, revision, versions.keySet(), target,
                    (name, field) -> Objects.equals(versions.get(name), field.stamp().value()));
        }
    }
    @Override public Map<String, DataValue> values() { return values; }

    @Override
    public Optional<DataValue> get(String key) {
        List<String> path = ObjectBuilder.path(codec, key);
        Map<String, DataValue> fields = values;
        for (int i = 0; i < path.size() - 1; i++) {
            DataValue parent = fields.get(path.get(i));
            if (parent == null) return Optional.empty();
            fields = codec.registry().object(parent).values();
        }
        return Optional.ofNullable(fields.get(path.getLast()));
    }

    private DataValue required(String key) {
        DataValue field = get(key).orElseThrow(() -> new NoSuchElementException("字段不存在 " + key));
        if (field.isNull()) throw new IllegalArgumentException("字段为显式空值 " + key);
        return field;
    }

    @Override
    public <J> J get(String key, Class<J> expectedType) {
        DataValue field = required(key);
        if (expectedType == DataObject.class) return expectedType.cast(codec.registry().object(field));
        if (expectedType == List.class) return expectedType.cast(codec.registry().list(field));
        return codec.registry().ownerOf(field).toJava(field, expectedType);
    }

    @Override public String getString(String key) { return get(key, String.class); }
    @Override public boolean getBoolean(String key) { return get(key, Boolean.class); }
    @Override public DataObject getObject(String key) { return get(key, DataObject.class); }
    @Override public List<DataValue> getList(String key) { return codec.registry().list(required(key)); }
    @Override public int getInt(String key) { return Math.toIntExact(getLong(key)); }

    @Override
    public long getLong(String key) {
        Number value = get(key, Number.class);
        if (value instanceof Long || value instanceof Integer || value instanceof Short || value instanceof Byte) {
            return value.longValue();
        }
        throw new IllegalArgumentException("字段不是整数 " + key);
    }

    @Override
    public double getDouble(String key) {
        Number value = get(key, Number.class);
        if (value instanceof Double || value instanceof Float) return value.doubleValue();
        throw new IllegalArgumentException("字段不是浮点数 " + key);
    }

    @Override public Builder toBuilder() { return new ObjectBuilder(this); }
    @Override public DataObject with(String key, Object value) { return toBuilder().set(key, value).build(); }
    @Override public DataObject without(String key) { return toBuilder().remove(key).build(); }

    @Override
    public DataObject with(String key, DataType type, Object value) {
        if (value == null) throw new IllegalArgumentException("显式空值请使用 putNull");
        return toBuilder().set(key, codec.registry().fromJava(type, value)).build();
    }

    static boolean sameValue(DataValue left, DataValue right) {
        if (left == right) return true;
        return Objects.equals(left, right);
    }

    @Override
    public DataObject merge(DataObject overrides) {
        Map<String, DataValue> merged = new LinkedHashMap<>(values);
        boolean changed = false;
        for (var field : overrides.values().entrySet()) {
            if (!sameValue(values.get(field.getKey()), field.getValue())) {
                merged.put(field.getKey(), field.getValue());
                changed = true;
            }
        }
        if (!changed) return this;
        codec.validate(merged);
        return new ObjectSnapshot(codec, UUID.randomUUID(), merged);
    }

    @Override
    public DataObject diff(DataObject target) {
        return delta(codec, revision, values.keySet(), target, (key, value) -> sameValue(values.get(key), value));
    }

    private static DataObject delta(DataObjectCodecImpl codec, UUID revision, Set<String> keys, DataObject target,
                                    java.util.function.BiPredicate<String, DataValue> unchanged) {
        var before = target.stamp();
        var set = new LinkedHashMap<String, DataValue>();
        var remove = new ArrayList<String>();
        var resultingOrder = new ArrayList<String>();
        for (String name : keys) {
            if (target.values().containsKey(name)) resultingOrder.add(name);
            else remove.add(name);
        }
        target.values().forEach((name, value) -> {
            if (!keys.contains(name)) resultingOrder.add(name);
            if (!unchanged.test(name, value)) set.put(name, value);
        });
        // 增量元数据是固定协议，调用方注册的 Java 默认表示只用于业务字段。
        Builder delta = codec.builder()
                .put("baseRevision", DataTypes.STRING, revision.toString())
                .put("targetRevision", DataTypes.STRING, target.revision().toString())
                .put("set", DataTypes.OBJECT, new ObjectSnapshot(codec, UUID.randomUUID(), set))
                .put("remove", DataTypes.LIST, encodedNames(codec, remove));
        List<String> order = List.copyOf(target.values().keySet());
        if (!order.equals(resultingOrder)) delta.put("order", DataTypes.LIST, encodedNames(codec, order));
        DataObject result = delta.build();
        if (!before.same(target.stamp())) throw new java.util.ConcurrentModificationException("生成差量时数据更新");
        return result;
    }

    private static List<DataValue> encodedNames(DataObjectCodecImpl codec, List<String> names) {
        return names.stream().map(key -> codec.registry().fromJava(DataTypes.STRING, key)).toList();
    }

    private String metadataString(DataValue value) {
        if (!DataTypes.STRING.equals(value.type())) throw new IllegalArgumentException("增量元数据需要内置字符串");
        return codec.registry().toJava(value, String.class);
    }

    private UUID readRevision(DataObject delta, String field) {
        String text = metadataString(delta.values().get(field));
        UUID id = UUID.fromString(text);
        if (!id.toString().equalsIgnoreCase(text)) throw new IllegalArgumentException("修订标识格式错误 " + field);
        return id;
    }

    private String name(DataValue item) {
        String key = metadataString(item);
        codec.key(key);
        return key;
    }

    @Override
    public DataObject apply(DataObject delta) {
        Set<String> keys = delta.values().keySet();
        boolean ordered = keys.contains("order");
        if (!keys.containsAll(DELTA_KEYS) || keys.size() != DELTA_KEYS.size() + (ordered ? 1 : 0)) {
            throw new IllegalArgumentException("增量缺少必需字段或含有未知字段");
        }
        if (!revision.equals(readRevision(delta, "baseRevision"))) {
            throw new IllegalStateException("增量基线不匹配，需要重新同步");
        }
        UUID target = readRevision(delta, "targetRevision");
        Map<String, DataValue> updates = codec.registry().object(delta.values().get("set")).values();
        Map<String, DataValue> result = new LinkedHashMap<>(values);
        for (DataValue item : codec.registry().list(delta.values().get("remove"))) {
            String key = name(item);
            if (updates.containsKey(key) || result.remove(key) == null) {
                throw new IllegalArgumentException("增量删除键冲突、重复或不存在 " + key);
            }
        }
        result.putAll(updates);
        if (ordered) {
            List<DataValue> order = codec.registry().list(delta.values().get("order"));
            if (order.size() != result.size()) throw new IllegalArgumentException("增量顺序表长度错误");
            var sorted = new LinkedHashMap<String, DataValue>();
            for (DataValue item : order) {
                String key = name(item);
                DataValue field = result.remove(key);
                if (field == null) throw new IllegalArgumentException("顺序表含有未知或重复键 " + key);
                sorted.put(key, field);
            }
            result = sorted;
        }
        if (target.equals(revision)) {
            if (!List.copyOf(result.keySet()).equals(List.copyOf(values.keySet()))
                    || updates.entrySet().stream().anyMatch(e -> !sameValue(values.get(e.getKey()), e.getValue()))) {
                throw new IllegalArgumentException("内容变更后不可复用基线修订标识");
            }
            return this;
        }
        codec.validate(result);
        return new ObjectSnapshot(codec, target, result);
    }
}

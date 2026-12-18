package org.blackhuhu.commandsystem.util.data_object;

import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.data.Value;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.util.data_object.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.util.infrastructure.ProducerStamp;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** 有序只读快照。派生新快照时可直接共享未变的字段。 */
public final class DataObject implements org.blackhuhu.commandsystem.api.DataObject {
    final DataObjectCodec codec;
    private final Map<String, Value> values;
    private final UUID revision;
    private final Stamp stamp = ProducerStamp.createSnapshot();

    public DataObject(DataObjectCodec codec, UUID revision, Map<String, Value> values) {
        this.codec = Objects.requireNonNull(codec);
        this.revision = Objects.requireNonNull(revision);
        var fields = new LinkedHashMap<String, Value>();
        values.forEach((key, field) -> fields.put(key, DataObjectContents.snapshot(codec.registry(), field)));
        this.values = Collections.unmodifiableMap(fields);
    }

    @Override public Stamp stamp() { return stamp; }
    @Override public UUID revision() { return revision; }

    @Override public Baseline baseline() {
        return new org.blackhuhu.commandsystem.util.data_object.Baseline(this);
    }

    @Override public Map<String, Value> values() { return values; }

    @Override
    public Optional<Value> get(String key) {
        List<String> path = org.blackhuhu.commandsystem.util.data_object.Builder.path(codec, key);
        Map<String, Value> fields = values;
        for (int i = 0; i < path.size() - 1; i++) {
            Value parent = fields.get(path.get(i));
            if (parent == null) return Optional.empty();
            fields = codec.registry().object(parent).values();
        }
        return Optional.ofNullable(fields.get(path.getLast()));
    }

    private Value required(String key) {
        return get(key).orElseThrow(() -> new NoSuchElementException("字段不存在 " + key));
    }

    @Override public DataValue getDataValue(String key) {
        if (required(key) instanceof DataValue data) return data;
        throw new IllegalArgumentException("字段为本地引用 " + key);
    }

    @Override public <J> J get(String key, Class<J> expectedType) {
        Value value = required(key);
        if (value instanceof org.blackhuhu.commandsystem.api.data.LocalValue<?> local) {
            if (!expectedType.isInstance(local.value())) throw new IllegalArgumentException("本地引用类型不符 " + key);
            return expectedType.cast(local.value());
        }
        var field = (DataValue) value;
        return codec.registry().ownerOf(field).toJava(field, expectedType);
    }

    @Override public String getString(String key) { return get(key, String.class); }
    @Override public boolean getBoolean(String key) { return get(key, Boolean.class); }
    @Override public org.blackhuhu.commandsystem.api.DataObject getObject(String key) { return codec.registry().object(required(key)); }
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

    @Override public org.blackhuhu.commandsystem.util.data_object.Builder toBuilder() {
        return new org.blackhuhu.commandsystem.util.data_object.Builder(this);
    }

    @Override public DataObject with(String key, Object value) { return toBuilder().set(key, value).build(); }
    @Override public DataObject withLocal(String key, Object reference) { return toBuilder().setLocal(key, reference).build(); }
    @Override public DataObject without(String key) { return toBuilder().remove(key).build(); }

    @Override
    public DataObject with(String key, DataType type, Object value) {
        if (value == null) throw new IllegalArgumentException("显式空值请使用 putNull");
        return toBuilder().set(key, codec.registry().fromJava(type, value)).build();
    }

    @Override
    public DataObject merge(org.blackhuhu.commandsystem.api.DataObject overrides) {
        Map<String, Value> merged = new LinkedHashMap<>(values);
        boolean changed = false;
        for (var field : overrides.values().entrySet()) {
            if (!Objects.equals(values.get(field.getKey()), field.getValue())) {
                merged.put(field.getKey(), field.getValue());
                changed = true;
            }
        }
        if (!changed) return this;
        codec.validate(merged);
        return updated(codec, this, merged);
    }

    static DataObject updated(DataObjectCodec codec, org.blackhuhu.commandsystem.api.DataObject before,
                              Map<String, Value> fields) {
        UUID id = before != null && Delta.sameData(before.values(), fields) ? before.revision() : UUID.randomUUID();
        return new DataObject(codec, id, fields);
    }

    @Override public org.blackhuhu.commandsystem.api.DataObject diff(org.blackhuhu.commandsystem.api.DataObject target) {
        return Delta.diff(this, target);
    }

    @Override public org.blackhuhu.commandsystem.api.DataObject apply(org.blackhuhu.commandsystem.api.DataObject delta) {
        return Delta.apply(this, delta);
    }
}

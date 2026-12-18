package org.blackhuhu.commandsystem.util.data_object;

import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.Value;
import org.blackhuhu.commandsystem.util.data_object.codec.DataObjectCodec;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 构建器只拥有顶层目录，子对象更新按路径复制。 */
public final class Builder implements org.blackhuhu.commandsystem.api.DataObject.Builder {
    private final DataObjectCodec codec;
    private Map<String, Value> fields;
    private DataObject snapshot;
    private DataObject previous;

    public Builder(DataObjectCodec codec) {
        this.codec = codec;
        fields = new LinkedHashMap<>();
    }

    Builder(DataObject source) {
        codec = source.codec;
        fields = new LinkedHashMap<>(source.values());
        snapshot = previous = source;
    }

    static List<String> path(DataObjectCodec codec, String key) {
        if (key == null || key.isEmpty()) throw new IllegalArgumentException("字段路径不能为空");
        if (key.indexOf('.') < 0 && key.indexOf('\\') < 0) {
            codec.key(key);
            return List.of(key);
        }
        List<String> parts = new ArrayList<>();
        StringBuilder part = new StringBuilder();
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (c == '.') {
                if (parts.size() + 1 >= codec.limits().depth()) throw new IllegalArgumentException("字段路径过深");
                String name = part.toString();
                codec.key(name);
                parts.add(name);
                part.setLength(0);
                continue;
            }
            if (c == '\\') {
                if (++i == key.length()) throw new IllegalArgumentException("字段路径末尾缺少转义字符");
                c = key.charAt(i);
                if (c != '\\' && c != '.') throw new IllegalArgumentException("未知的字段路径转义 " + c);
            }
            if (part.length() >= codec.limits().keyBytes()) throw new IllegalArgumentException("字段名过长");
            part.append(c);
        }
        String name = part.toString();
        codec.key(name);
        parts.add(name);
        return parts;
    }

    private Value convert(String key, Object input) {
        if (input == null) throw new IllegalArgumentException("字段 " + key + " 不能直接传入 null，请使用 putNull");
        if (input instanceof Value value) return value;
        try {
            return codec.registry().fromJava(input);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("字段 " + key + " 转换失败，" + e.getMessage(), e);
        }
    }

    @Override public Builder put(String key, Value value) { return put(key, (Object) value); }
    @Override public Builder put(String key, Object value) { return write(key, convert(key, value), false); }
    @Override public Builder putLocal(String key, Object value) { return write(key, new LocalValue<>(value), false); }
    @Override public Builder setLocal(String key, Object value) { return write(key, new LocalValue<>(value), true); }
    @Override public Builder putNull(String key) { return write(key, codec.registry().nullValue(), false); }
    @Override public Builder set(String key, Object value) { return write(key, convert(key, value), true); }
    @Override public Builder remove(String key) { return write(key, null, true); }

    @Override
    public Builder put(String key, DataType type, Object value) {
        if (value == null) throw new IllegalArgumentException("显式空值请使用 putNull");
        return write(key, codec.registry().fromJava(type, value), false);
    }

    private Builder write(String key, Value value, boolean overwrite) {
        if (edit(fields, path(codec, key), 0, value, overwrite)) snapshot = null;
        return this;
    }

    private Map<String, Value> children(Value parent) {
        return parent == null ? new LinkedHashMap<>() : new LinkedHashMap<>(codec.registry().object(parent).values());
    }

    private Value wrap(Value old, Map<String, Value> children) {
        var previous = old == null ? null : codec.registry().object(old);
        return codec.registry().fromJava(DataTypes.OBJECT, DataObject.updated(codec, previous, children));
    }

    /** null 只在此处表示删除。回溯时才写入父目录，失败不会留下半条路径。 */
    private boolean edit(Map<String, Value> local, List<String> path, int index, Value value, boolean overwrite) {
        String key = path.get(index);
        Value old = local.get(key);
        if (value == null && old == null) return false;
        if (old == null && local.size() >= codec.limits().fields()) {
            throw new IllegalArgumentException("对象字段数量超限");
        }
        if (index + 1 < path.size()) {
            Map<String, Value> child = children(old);
            if (!edit(child, path, index + 1, value, overwrite)) return false;
            local.put(key, wrap(old, child));
        } else if (value == null) {
            local.remove(key);
        } else {
            if (!overwrite && old != null) throw new IllegalArgumentException("重复字段 " + key);
            if (Objects.equals(old, value)) return false;
            local.put(key, value);
        }
        return true;
    }

    @Override public Builder putAll(Map<String, ?> input) { return batch(input, false); }
    @Override public Builder putPaths(Map<String, ?> input) { return batch(input, true); }

    /** 暂存的叶子为 Value，分支为 Batch。共用前缀的写入只需复制一次子目录。 */
    private static final class Batch {
        final Map<String, Object> members = new LinkedHashMap<>();

        void insert(List<String> path, Value value) {
            Batch parent = this;
            for (int i = 0; i < path.size() - 1; i++) {
                Object branch = parent.members.computeIfAbsent(path.get(i), ignored -> new Batch());
                if (!(branch instanceof Batch child)) throw new IllegalArgumentException("路径前缀冲突 " + path);
                parent = child;
            }
            if (parent.members.putIfAbsent(path.getLast(), value) != null) {
                throw new IllegalArgumentException("路径重复或前缀冲突 " + path);
            }
        }
    }

    private Builder batch(Map<?, ?> input, boolean paths) {
        if (input == null) throw new IllegalArgumentException("字段表不能为 null");
        if (input.size() > codec.limits().elements()
                || !paths && input.size() > codec.limits().fields() - fields.size()) {
            throw new IllegalArgumentException("批量字段超过数量上限");
        }
        if (input.isEmpty()) return this;
        Batch batch = new Batch();
        for (var e : input.entrySet()) {
            if (!(e.getKey() instanceof String key)) throw new IllegalArgumentException("字段名必须是字符串");
            if (!paths) codec.key(key);
            List<String> path = paths ? path(codec, key) : List.of(key);
            batch.insert(path, e.getValue() == null ? codec.registry().nullValue() : convert(key, e.getValue()));
        }
        var staged = new LinkedHashMap<>(fields);
        append(staged, batch);
        codec.validate(staged);
        fields = staged;
        snapshot = null;
        return this;
    }

    private void append(Map<String, Value> target, Batch batch) {
        batch.members.forEach((name, addition) -> {
            if (addition instanceof Batch nested) {
                Map<String, Value> child = children(target.get(name));
                append(child, nested);
                target.put(name, wrap(target.get(name), child));
            } else if (target.putIfAbsent(name, (Value) addition) != null) {
                throw new IllegalArgumentException("重复字段 " + name);
            }
        });
    }

    @Override
    public DataObject build() {
        if (snapshot == null) {
            codec.validate(fields);
            snapshot = previous = DataObject.updated(codec, previous, fields);
        }
        return snapshot;
    }
}

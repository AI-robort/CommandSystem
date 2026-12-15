package org.blackhuhu.commandsystem.util.data_object;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.squiddev.cobalt.LuaValue;

import java.util.Arrays;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/** 每次提交替换整个版本。锁只合并同一字段同一版本的转换，过期任务只能写自己的旧版本。 */
final class DataValueImpl extends VersionNode implements DataValue {
    private record Slot<T>(Stamp consumed, T value) {
        Slot<T> stale() { return value == null ? this : new Slot<>(consumed, null); }
    }

    private static final class State {
        final Stamp version;
        final DataType declared;
        final Form origin;
        volatile Slot<Object> java;
        volatile Slot<LuaValue> lua;
        volatile Slot<byte[]> binary;

        State(Stamp version, DataType type, Form origin, Object value, LuaValue script, byte[] bytes, State old) {
            this.version = version;
            this.declared = type;
            this.origin = origin;
            java = value != null || old == null ? new Slot<>(value == null ? null : version, value) : old.java.stale();
            lua = script != null || old == null ? new Slot<>(script == null ? null : version, script) : old.lua.stale();
            binary = bytes != null || old == null ? new Slot<>(bytes == null ? null : version, bytes) : old.binary.stale();
        }
    }

    final DataCodecRegistryImpl registry;
    private volatile State state;

    DataValueImpl(DataCodecRegistryImpl registry, DataType type, Object value, LuaValue script, byte[] bytes) {
        this.registry = registry;
        Form source = bytes != null ? Form.BINARY : script != null ? Form.LUA : Form.JAVA;
        state = new State(stamp(), type, source, value, script, bytes, null);
        children(child -> child.attach(this));
    }

    DataValueImpl readOnlyCopy() {
        if (readOnly) return this;
        State s = current();
        DataValueImpl copy;
        if (DataTypes.NULL.equals(s.declared)) {
            copy = new DataValueImpl(registry, s.declared, null, null, new byte[0]);
        } else if (DataTypes.OBJECT.equals(s.declared)) {
            Object data = DataObjectContents.readOnly((DataObject) javaValue());
            copy = new DataValueImpl(registry, s.declared, data, null, null);
        } else if (DataTypes.LIST.equals(s.declared)) {
            var fields = ((List<?>) javaValue()).stream().map(item -> ((DataValueImpl) item).readOnlyCopy()).toList();
            copy = new DataValueImpl(registry, s.declared, fields, null, null);
        } else if (s.binary.value != null) {
            copy = new DataValueImpl(registry, s.declared == null ? type(s) : s.declared, null, null, s.binary.value);
        } else {
            Object value = javaValue();
            copy = new DataValueImpl(registry, s.declared, registry.isolate(this, value), null, null);
        }
        check(s);
        copy.readOnly = true;
        return copy;
    }

    private State current() {
        State s = state;
        if (s.version != stamp()) s = state;
        return s;
    }

    private void check(State s) {
        if (s.version != stamp()) throw new ConcurrentModificationException("转换期间字段已经更新");
    }

    DataType declared() { return current().declared; }

    private DataType type(State s) {
        if (s.declared != null) return s.declared;
        return registry.inferJavaType(s.java.value).orElseThrow(() -> new IllegalArgumentException(
                "没有唯一的协议类型 " + s.java.value.getClass().getName()));
    }

    @Override public DataType type() { return type(current()); }
    @Override public boolean isNull() { return DataTypes.NULL.equals(declared()); }

    @Override public Optional<Stamp> snapshotStamp(Form form) {
        State s = current();
        return Optional.ofNullable(switch (form) {
            case JAVA -> s.java.consumed;
            case LUA -> s.lua.consumed;
            case BINARY -> s.binary.consumed;
        });
    }

    void children(Consumer<VersionNode> action) {
        Object value = state.java.value;
        if (value instanceof ObjectSnapshot object) action.accept(object);
        else if (DataTypes.LIST.equals(state.declared) && value instanceof List<?> list) {
            for (Object element : list) if (element instanceof VersionNode node) action.accept(node);
        }
    }

    private void writable() {
        if (readOnly) throw new UnsupportedOperationException("只读字段");
    }

    @Override public void commitJava(Object value) {
        writable();
        if (value instanceof DataValue) throw new IllegalArgumentException("请提交字段的 Java 值");
        DataType type = declared();
        var next = type == null ? registry.fromJava(value) : registry.fromJava(type, value);
        if (!(next instanceof DataValueImpl field) || next == this) throw new IllegalArgumentException("非法字段引用");
        publish(List.of(this), field);
    }

    @Override public void commitLua(DataType type, LuaValue value) {
        writable();
        publish(List.of(this), (DataValueImpl) registry.fromLua(type, value));
    }

    @Override public void commitBytes(DataType type, byte[] bytes) {
        writable();
        publish(List.of(this), (DataValueImpl) registry.fromBytes(type, bytes));
    }

    void validateCommit(DataValueImpl next) {
        if (readOnly) throw new UnsupportedOperationException("只读字段");
        if (next == null) {
            if (isNull()) throw new IllegalArgumentException("不能提交空值引用");
            if (state.java.value == null) throw new IllegalStateException("当前版本没有 Java 表示");
        } else if (next.registry != registry || state.declared != null && !state.declared.equals(next.state.declared)) {
            throw new IllegalArgumentException("字段类型或注册表冲突");
        }
    }

    @Override void changed(Tick next, DataValueImpl replacement) {
        State old = state;
        if (replacement == null) {
            state = new State(next, old.declared, Form.JAVA, old.java.value, null, null, old);
        } else {
            children(child -> child.detach(this));
            State src = replacement.state;
            state = new State(next, src.declared, src.origin, src.java.value, src.lua.value, src.binary.value, old);
            children(child -> child.attach(this));
        }
    }

    boolean hasJava() { return current().java.value != null; }

    Object javaValue() {
        State s = current();
        Object value = javaValue(s);
        check(s);
        return value;
    }

    private Object javaValue(State s) {
        Object value = s.java.value;
        if (value != null) return value;
        synchronized (s) {
            if (s.java.value != null) return s.java.value;
            DataType type = type(s);
            value = s.lua.value != null ? registry.decodeLua(type, s.lua.value) : registry.decodeBinary(type, s.binary.value);
            check(s);
            s.java = new Slot<>(s.version, Objects.requireNonNull(value));
            if (DataTypes.OBJECT.equals(type) || DataTypes.LIST.equals(type)) {
                // Lua 表首次展开为 Java 容器时才出现反向边。
                children(child -> child.attach(this));
            }
            check(s);
            return value;
        }
    }

    LuaValue luaValue() {
        State s = current();
        LuaValue value = s.lua.value;
        if (value == null) synchronized (s) {
            value = s.lua.value;
            if (value == null) {
                value = isNull() ? org.squiddev.cobalt.Constants.NIL : registry.encodeLua(type(s), javaValue(s));
                check(s);
                s.lua = new Slot<>(s.version, value);
            }
        }
        check(s);
        return LuaData.copy(value);
    }

    @Override public byte[] bytes() {
        State s = current();
        byte[] value = s.binary.value;
        if (value == null) synchronized (s) {
            value = s.binary.value;
            if (value == null) {
                value = DataTypes.NULL.equals(s.declared) ? new byte[0] : registry.encodeBinary(type(s), javaValue(s));
                check(s);
                s.binary = new Slot<>(s.version, value);
            }
        }
        check(s);
        return value.clone();
    }

    /** 仅比较原有表示。不能为了判断本地修改去查转换器，也不能让缓存预热改变比较结果。 */
    @Override public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof DataValueImpl v)) return false;
        State a = current(), b = v.current();
        if (a.origin != b.origin || !Objects.equals(a.declared, b.declared)) return false;
        return switch (a.origin) {
            case JAVA -> Objects.deepEquals(a.java.value, b.java.value);
            case BINARY -> Arrays.equals(a.binary.value, b.binary.value);
            case LUA -> a.lua.value.equals(b.lua.value);
        };
    }

    @Override public int hashCode() {
        State s = current();
        return 31 * Objects.hashCode(s.declared) + switch (s.origin) {
            case JAVA -> s.java.value instanceof byte[] bytes ? Arrays.hashCode(bytes) : s.java.value.hashCode();
            case BINARY -> Arrays.hashCode(s.binary.value);
            case LUA -> s.lua.value.hashCode();
        };
    }
}

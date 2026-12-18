package org.blackhuhu.commandsystem.util.data_object;

import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.util.infrastructure.ProducerStamp;

/** 本地字段按原始引用身份比较，替换引用不会改动引用本身。 */
public final class LocalValue<T> implements org.blackhuhu.commandsystem.api.data.LocalValue<T> {
    private record State<T>(T reference, Stamp stamp) {}

    private volatile State<T> state;

    public LocalValue(T reference) {
        if (reference == null) throw new IllegalArgumentException("本地引用不能为空");
        state = new State<>(reference, ProducerStamp.createSnapshot());
    }

    @Override public T value() { return state.reference(); }
    @Override public boolean isNull() { return false; }
    @Override public Stamp stamp() { return state.stamp(); }

    @SuppressWarnings("unchecked")
    synchronized boolean replaceIfCompatible(Object reference) {
        if (reference.getClass() != value().getClass()) return false;
        state = new State<>((T) reference, ProducerStamp.createSnapshot());
        return true;
    }

    @Override public boolean equals(Object other) {
        return this == other || other instanceof LocalValue<?> field && field.value() == value();
    }

    @Override public int hashCode() { return System.identityHashCode(value()); }
}

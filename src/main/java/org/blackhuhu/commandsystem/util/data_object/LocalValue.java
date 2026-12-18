package org.blackhuhu.commandsystem.util.data_object;

import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.util.infrastructure.ProducerStamp;

/** 原始引用仅在同端使用，按对象身份比较。 */
final class LocalValue<T> implements org.blackhuhu.commandsystem.api.data.LocalValue<T> {
    private final T reference;
    private final Stamp stamp = ProducerStamp.createSnapshot();

    LocalValue(T reference) {
        if (reference == null) throw new IllegalArgumentException("本地引用不能为空");
        this.reference = reference;
    }

    @Override public T value() { return reference; }
    @Override public boolean isNull() { return false; }
    @Override public Stamp stamp() { return stamp; }

    @Override public boolean equals(Object other) {
        return other instanceof LocalValue<?> field && field.reference == reference;
    }

    @Override public int hashCode() { return System.identityHashCode(reference); }
}

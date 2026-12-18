package org.blackhuhu.commandsystem.util.data_object.snapshot;

import java.util.Arrays;

/** 字节快照只向外提供副本。 */
public final class BinarySnapshot {
    private final byte[] bytes;

    public BinarySnapshot(byte[] input, int limit) {
        if (input == null || input.length > limit) throw new IllegalArgumentException("字段编码为空或超限");
        bytes = input.clone();
    }

    public int size() { return bytes.length; }
    public byte[] copy() { return bytes.clone(); }

    @Override public boolean equals(Object other) {
        return other instanceof BinarySnapshot snapshot && Arrays.equals(bytes, snapshot.bytes);
    }

    @Override public int hashCode() { return Arrays.hashCode(bytes); }
}

package org.blackhuhu.commandsystem.util.data_object.binary;

import java.util.Arrays;

/** 协议内容独占字节数组。编解码器和业务调用方只取得副本。 */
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

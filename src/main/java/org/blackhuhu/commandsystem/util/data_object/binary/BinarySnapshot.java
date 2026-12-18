package org.blackhuhu.commandsystem.util.data_object.binary;

import java.nio.ByteBuffer;

/** 独占输入副本。嵌套容器可共享同一份只读缓冲区，避免逐层复制整棵子树。 */
public final class BinarySnapshot {
    private final ByteBuffer bytes;

    public BinarySnapshot(byte[] input, int limit) {
        if (input == null || input.length > limit) throw new IllegalArgumentException("字段编码为空或超限");
        bytes = ByteBuffer.wrap(input.clone()).asReadOnlyBuffer();
    }

    private BinarySnapshot(ByteBuffer slice) { bytes = slice; }

    public BinarySnapshot slice(int offset, int length) {
        return new BinarySnapshot(bytes.slice(offset, length));
    }

    public int size() { return bytes.remaining(); }

    public byte[] copy() {
        byte[] result = new byte[size()];
        bytes.get(0, result);
        return result;
    }

    @Override public boolean equals(Object other) {
        return other instanceof BinarySnapshot snapshot && bytes.equals(snapshot.bytes);
    }

    @Override public int hashCode() { return bytes.hashCode(); }
}

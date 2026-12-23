package org.blackhuhu.commandsystem.database.table;

import org.jetbrains.annotations.ApiStatus;

import java.util.Map;

/** 只含已编码的账号数据。字节由编码器独立生成，发布后不原地修改。 */
@ApiStatus.Internal
public record NodeSnapshot(byte[] data, Map<String, byte[]> configs) {
    static final NodeSnapshot EMPTY = new NodeSnapshot(null, Map.of());

    public NodeSnapshot { configs = Map.copyOf(configs); }

    boolean empty() { return data == null && configs.isEmpty(); }
}

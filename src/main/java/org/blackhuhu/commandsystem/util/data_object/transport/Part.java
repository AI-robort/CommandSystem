package org.blackhuhu.commandsystem.util.data_object.transport;

import java.util.UUID;

/** 由分段器移交一份独占的字节切片，外部只能读取副本。 */
record Part(UUID transferId, int index, int count, int totalBytes, byte[] bytes)
        implements org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part {
    @Override public byte[] bytes() { return bytes.clone(); }
}

package org.blackhuhu.commandsystem.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;
import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer;

import java.util.UUID;

/** 数据库与指令载荷共用分段格式，各自维护独立的在途缓存。 */
public final class ObjectParts {
    private ObjectParts() {}

    public static final int PART_BYTES = 30 * 1024;
    public static final StreamCodec<FriendlyByteBuf, Part> CODEC = StreamCodec.of((buffer, part) -> {
        buffer.writeUUID(part.transferId());
        buffer.writeVarInt(part.index());
        buffer.writeVarInt(part.count());
        buffer.writeVarInt(part.totalBytes());
        buffer.writeByteArray(part.bytes());
    }, buffer -> new Received(buffer.readUUID(), buffer.readVarInt(), buffer.readVarInt(),
            buffer.readVarInt(), buffer.readByteArray(PART_BYTES)));

    private record Received(UUID transferId, int index, int count, int totalBytes, byte[] bytes) implements Part {
        @Override public byte[] bytes() { return bytes.clone(); }
    }

    public static DataObjectTransfer.Limits limits(DataCodecRegistry codec) {
        int max = codec.limits().objectBytes();
        return new DataObjectTransfer.Limits(PART_BYTES, Math.ceilDiv(max, PART_BYTES), 16, 2L * max, 30_000);
    }
}

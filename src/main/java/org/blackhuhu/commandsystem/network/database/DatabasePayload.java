package org.blackhuhu.commandsystem.network.database;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;

import org.blackhuhu.commandsystem.network.ObjectParts;

/** 两个方向分别协商载荷 ID，共用同一套分段格式。 */
record DatabasePayload(Type<DatabasePayload> type, Part part) implements CustomPacketPayload {
    static final Type<DatabasePayload> TO_SERVER = type("database_request");
    static final Type<DatabasePayload> TO_CLIENT = type("database_response");

    // 服务端入站上限为 32767 字节，给载荷键、UUID、序号和长度留出空间。
    static final int PART_BYTES = ObjectParts.PART_BYTES;

    private static Type<DatabasePayload> type(String path) {
        return new Type<>(ResourceLocation.fromNamespaceAndPath(Commandsystem.MODID, path));
    }

    static StreamCodec<FriendlyByteBuf, DatabasePayload> codec(Type<DatabasePayload> type) {
        return ObjectParts.CODEC.map(part -> new DatabasePayload(type, part), DatabasePayload::part);
    }
}

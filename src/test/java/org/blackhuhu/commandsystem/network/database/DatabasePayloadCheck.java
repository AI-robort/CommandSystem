package org.blackhuhu.commandsystem.network.database;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.util.data_object.transport.DataObjectTransfer;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromMap;

/** 使用实际 Minecraft 缓冲区检查数据库分段载荷，无需启动游戏。 */
public final class DatabasePayloadCheck {
    private DatabasePayloadCheck() {}

    public static void main(String[] args) {
        for (var type : List.of(DatabasePayload.TO_SERVER, DatabasePayload.TO_CLIENT)) {
            roundTrip(type);
            rejectOversize(type);
        }
    }

    private static void roundTrip(Type<DatabasePayload> type) {
        var types = DataObjectTypeRegister.builtins();
        var sender = types.create();
        var receiver = types.create();
        String text = "数据库".repeat(9_000);
        DataObject object = fromMap(sender, Map.of("body", text));
        var codec = DatabasePayload.codec(type);
        try (var out = new DataObjectTransfer(sender, DatabaseChannel.limits(sender));
             var in = new DataObjectTransfer(receiver, DatabaseChannel.limits(receiver))) {
            DataObject received = null;
            for (var part : out.split(object)) {
                check(received == null && part.count() > 1);
                var buffer = new FriendlyByteBuf(Unpooled.buffer());
                try {
                    codec.encode(buffer, new DatabasePayload(type, part));
                    check(buffer.readableBytes() < 32767);
                    DatabasePayload payload = codec.decode(buffer);
                    check(payload.type().equals(type) && !buffer.isReadable());
                    check(payload.part().transferId().equals(part.transferId()));
                    payload.part().bytes()[0]++;
                    received = in.accept(payload.part()).orElse(null);
                } finally {
                    buffer.release();
                }
            }
            check(received != null && received.values().equals(object.values()));
            check(text.equals(received.get("body").orElseThrow().toJava(String.class)));
        }
    }

    private static void rejectOversize(Type<DatabasePayload> type) {
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            buffer.writeUUID(UUID.randomUUID());
            buffer.writeVarInt(0);
            buffer.writeVarInt(1);
            buffer.writeVarInt(DatabasePayload.PART_BYTES + 1);
            buffer.writeVarInt(DatabasePayload.PART_BYTES + 1);
            DatabasePayload.codec(type).decode(buffer);
            throw new AssertionError("不应接收超限分段");
        } catch (DecoderException expected) {
            // 在读取分段内容前拒绝超限长度。
        } finally {
            buffer.release();
        }
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("数据库载荷检查失败");
    }
}

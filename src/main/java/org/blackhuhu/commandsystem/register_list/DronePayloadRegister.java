package org.blackhuhu.commandsystem.register_list;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.event.backend.DroneServerEvents;
import org.blackhuhu.commandsystem.subsystem.drone.DroneBackend;
import org.jetbrains.annotations.ApiStatus;

/** 仅传观察意图和应答。真实身份由收包连接提供，区块坐标只允许从服务端下发。 */
@ApiStatus.Internal
@EventBusSubscriber(modid = Commandsystem.MODID)
public final class DronePayloadRegister {
    private DronePayloadRegister() {}

    public enum Action { OPEN, RESUME, FOCUS, ARRIVED, KEEP, CLOSE }

    public record Intent(long generation, long id, int step, Action action, int dx, int dz)
            implements CustomPacketPayload {
        private static final Type<Intent> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(Commandsystem.MODID, "drone_intent"));
        private static final StreamCodec<FriendlyByteBuf, Intent> CODEC = StreamCodec.of(
                (buf, msg) -> buf.writeVarLong(msg.generation).writeVarLong(msg.id).writeVarInt(msg.step)
                        .writeEnum(msg.action).writeByte(msg.dx).writeByte(msg.dz),
                buf -> new Intent(buf.readVarLong(), buf.readVarLong(), buf.readVarInt(), buf.readEnum(Action.class),
                        buf.readByte(), buf.readByte()));
        @Override public Type<Intent> type() { return TYPE; }
    }

    public record Reply(long generation, long id, int step, String code, ResourceLocation dimension, ChunkPos center)
            implements CustomPacketPayload {
        private static final Type<Reply> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(Commandsystem.MODID, "drone_reply"));
        private static final StreamCodec<FriendlyByteBuf, Reply> CODEC = StreamCodec.of(
                (buf, msg) -> buf.writeVarLong(msg.generation).writeVarLong(msg.id).writeVarInt(msg.step).writeUtf(msg.code, 64)
                        .writeResourceLocation(msg.dimension).writeChunkPos(msg.center),
                buf -> new Reply(buf.readVarLong(), buf.readVarLong(), buf.readVarInt(), buf.readUtf(64),
                        buf.readResourceLocation(), buf.readChunkPos()));
        @Override public Type<Reply> type() { return TYPE; }
    }

    @SubscribeEvent
    private static void register(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar("3");
        registrar.playToServer(Intent.TYPE, Intent.CODEC, (message, context) -> {
            if (context.player() instanceof ServerPlayer player)
                DroneServerEvents.receive(player, context.connection(), message);
        });
        registrar.playToClient(Reply.TYPE, Reply.CODEC, (message, context) ->
                DroneBackend.receive(context.connection(), message));
    }
}

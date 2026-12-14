package org.blackhuhu.commandsystem.dashboard.drone;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.Event;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import org.blackhuhu.commandsystem.Commandsystem;

import java.util.UUID;

/** 只传会话和观察位置，区块及实体沿用原版连接。两端处理器均在本端主线程运行。 */
@EventBusSubscriber(modid = Commandsystem.MODID)
public record DroneSignal(UUID session, Action action, long epoch, String pack, ResourceLocation dimension,
                   double x, double z) implements CustomPacketPayload {
    public enum Action { OPEN, FOCUS, READY, CLOSE }
    public static final Type<DroneSignal> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(Commandsystem.MODID, "drone"));
    private static final StreamCodec<FriendlyByteBuf, DroneSignal> CODEC = StreamCodec.of((buf, signal) -> {
        buf.writeUUID(signal.session);
        buf.writeEnum(signal.action);
        buf.writeVarLong(signal.epoch);
        buf.writeUtf(signal.pack, 1024);
        buf.writeResourceLocation(signal.dimension);
        buf.writeDouble(signal.x);
        buf.writeDouble(signal.z);
    }, buf -> new DroneSignal(buf.readUUID(), buf.readEnum(Action.class), buf.readVarLong(), buf.readUtf(1024),
            buf.readResourceLocation(), buf.readDouble(), buf.readDouble()));

    @Override public Type<DroneSignal> type() { return TYPE; }

    DroneSignal with(Action next) {
        return new DroneSignal(session, next, epoch, pack, dimension, x, z);
    }

    /** 只交给已经装入的客户端后端，迟到的结果不能重新实例化模块。 */
    public static final class Received extends Event {
        private final DroneSignal signal;
        private Received(DroneSignal signal) { this.signal = signal; }
        public DroneSignal signal() { return signal; }
    }

    @SubscribeEvent
    public static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("1").optional().playBidirectional(TYPE, CODEC, (signal, context) -> {
            if (context.flow() == PacketFlow.SERVERBOUND) {
                if (context.player() instanceof ServerPlayer player && player.connection == context.listener())
                    DroneTracking.receive(player, signal);
            } else if (context.listener().isAcceptingMessages()
                    && context.connection().getPacketListener() == context.listener()) {
                NeoForge.EVENT_BUS.post(new Received(signal));
            }
        });
    }
}

package org.blackhuhu.commandsystem.register_list;

import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;
import org.blackhuhu.commandsystem.event.data_base.DatabaseConnections;
import org.blackhuhu.commandsystem.network.ObjectParts;

/** 数据库使用自己的载荷和连接会话，复用统一的 DataObject 分段格式。 */
@EventBusSubscriber(modid = Commandsystem.MODID)
public final class DatabasePayloadRegister {
    private DatabasePayloadRegister() {}

    public record Payload(Part part) implements CustomPacketPayload {
        private static final Type<Payload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(Commandsystem.MODID, "database"));
        @Override public Type<Payload> type() { return TYPE; }
    }

    @SubscribeEvent
    private static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("1").playBidirectional(Payload.TYPE, ObjectParts.CODEC.map(Payload::new, Payload::part),
                (payload, context) -> {
                    if (context.flow() == PacketFlow.CLIENTBOUND)
                        DatabaseConnections.Client.receive(context.connection(), payload.part());
                    else DatabaseConnections.receive(context.connection(), payload.part());
                });
    }
}

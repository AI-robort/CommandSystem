package org.blackhuhu.commandsystem.database;

import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;
import org.blackhuhu.commandsystem.database.client.ClientDatabaseEvents;
import org.blackhuhu.commandsystem.database.server.ServerDatabaseEvents;
import org.blackhuhu.commandsystem.network.ObjectParts;

import java.nio.file.Path;

/** 两端共用的游戏目录和网络协议。逻辑端自行管理会话与数据库生命周期。 */
@EventBusSubscriber(modid = Commandsystem.MODID)
public final class DatabaseEvents {
    private DatabaseEvents() {}

    public static Path cacheDirectory() {
        return FMLPaths.GAMEDIR.get().resolve("Command_system/cache");
    }

    public record Payload(Part part) implements CustomPacketPayload {
        static final Type<Payload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(Commandsystem.MODID, "database"));
        @Override public Type<Payload> type() { return TYPE; }
    }

    @SubscribeEvent
    private static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("1").playBidirectional(Payload.TYPE, ObjectParts.CODEC.map(Payload::new, Payload::part),
                (message, context) -> {
                    if (context.flow() == PacketFlow.CLIENTBOUND) {
                        ClientDatabaseEvents.receive(context.connection(), message.part());
                    } else if (context.player() instanceof ServerPlayer player) {
                        ServerDatabaseEvents.receive(player, context.connection(), message.part());
                    }
                });
    }
}

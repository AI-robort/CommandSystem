package org.blackhuhu.commandsystem.event.backend;

import net.minecraft.network.Connection;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;
import org.blackhuhu.commandsystem.backend.ServerBackend;
import org.blackhuhu.commandsystem.backend.command.CommandDispatcher;
import org.blackhuhu.commandsystem.network.command.CommandSession;
import org.blackhuhu.commandsystem.network.command.CommandWire;

import java.util.IdentityHashMap;
import java.util.Map;

@EventBusSubscriber(modid = Commandsystem.MODID)
public final class ServerBackendEvents {
    private ServerBackendEvents() {}
    private static CommandDispatcher dispatcher;
    private static final Map<Connection, CommandSession> ONLINE = new IdentityHashMap<>();

    @SubscribeEvent(priority = EventPriority.LOWEST)
    private static void start(ServerStartingEvent event) {
        dispatcher = ServerBackend.Lifecycle.start(event.getServer(), System::nanoTime);
    }

    @SubscribeEvent
    private static void login(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        var connection = player.connection.getConnection();
        ONLINE.put(connection, dispatcher.connect(player.getUUID(), connection::isConnected,
                part -> PacketDistributor.sendToPlayer(player, new CommandWire(part))));
    }

    public static void receive(Connection source, Part part) {
        var session = ONLINE.get(source);
        if (session != null) session.receive(part);
    }

    @SubscribeEvent
    private static void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (dispatcher != null && event.getEntity() instanceof ServerPlayer player)
            dispatcher.disconnect(ONLINE.remove(player.connection.getConnection()));
    }

    @SubscribeEvent
    private static void tick(ServerTickEvent.Post event) {
        if (dispatcher != null) dispatcher.tick();
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    private static void stop(ServerStoppingEvent event) {
        DroneServerEvents.stop(event.getServer());
        ServerBackend.Lifecycle.stop();
        ONLINE.clear();
        dispatcher = null;
    }
}

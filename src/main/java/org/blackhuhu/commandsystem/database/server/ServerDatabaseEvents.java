package org.blackhuhu.commandsystem.database.server;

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
import org.blackhuhu.commandsystem.database.DatabaseEvents;
import org.blackhuhu.commandsystem.database.network.ServerSession;
import org.blackhuhu.commandsystem.event.FileWatchEvents;
import org.jetbrains.annotations.ApiStatus;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** 只在本端生命周期内装配账号管理器，按照实际连接转交分段。 */
@EventBusSubscriber(modid = Commandsystem.MODID)
public final class ServerDatabaseEvents {
    private ServerDatabaseEvents() {}

    private record Connected(Connection connection, ServerSession session) {}
    private static final Map<UUID, Connected> ONLINE = new HashMap<>();

    @ApiStatus.Internal
    public static void receive(ServerPlayer player, Connection source, Part part) {
        var online = ONLINE.get(player.getUUID());
        if (online != null && online.connection == source) online.session.receive(part);
    }

    @SubscribeEvent(priority = EventPriority.LOW)
    private static void start(ServerStartingEvent event) {
        var server = event.getServer();
        var saved = server.overworld().getDataStorage().computeIfAbsent(AccountSavedData.FACTORY, AccountSavedData.NAME);
        ServerAccountManager.start(saved, DatabaseEvents.cacheDirectory(), FileWatchEvents.files(), FileWatchEvents.watcher());
        var manager = ServerAccountManager.current();
        manager.onBindingChanged(id -> server.execute(() -> {
            var player = ONLINE.get(id);
            if (player != null) player.session.bind();
        }));
        manager.baking().warmUp();
    }

    @SubscribeEvent
    private static void login(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        UUID id = player.getUUID();
        var manager = ServerAccountManager.current();
        var session = manager.connect(id,
                part -> PacketDistributor.sendToPlayer(player, new DatabaseEvents.Payload(part)), player.serverLevel().getServer());
        var old = ONLINE.put(id, new Connected(player.connection.getConnection(), session));
        if (old != null) old.session.close();
        manager.login(id);
    }

    @SubscribeEvent
    private static void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        var online = ONLINE.get(player.getUUID());
        if (online != null && online.connection == player.connection.getConnection()) {
            ONLINE.remove(player.getUUID());
            online.session.close();
            ServerAccountManager.current().disconnect(player.getUUID());
        }
    }

    @SubscribeEvent
    private static void tick(ServerTickEvent.Post event) {
        ONLINE.values().forEach(player -> player.session.tick());
    }

    @SubscribeEvent
    private static void stop(ServerStoppingEvent event) {
        ONLINE.values().forEach(player -> player.session.close());
        ONLINE.clear();
        ServerAccountManager.stop();
    }
}

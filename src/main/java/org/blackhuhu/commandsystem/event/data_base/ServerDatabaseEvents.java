package org.blackhuhu.commandsystem.event.data_base;

import net.minecraft.network.Connection;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.database.server.AccountSavedData;
import org.blackhuhu.commandsystem.event.FileWatchEvents;
import org.blackhuhu.commandsystem.network.database.ServerSession;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionException;

/** 只在本端生命周期内装配账号管理器，按照实际连接转交分段。 */
@EventBusSubscriber(modid = Commandsystem.MODID)
final class ServerDatabaseEvents extends ServerAccountManager.Lifecycle {
    private ServerDatabaseEvents() {}

    private record Connected(Connection connection, ServerSession session) {}
    private static final Map<UUID, Connected> ONLINE = new HashMap<>();

    static void receive(ServerPlayer player, Connection source, Part part) {
        var online = ONLINE.get(player.getUUID());
        if (online != null && online.connection == source) online.session.receive(part);
    }

    @SubscribeEvent(priority = EventPriority.LOW)
    private static void start(ServerStartingEvent event) {
        var server = event.getServer();
        var saved = server.overworld().getDataStorage().computeIfAbsent(AccountSavedData.FACTORY, AccountSavedData.NAME);
        startServer(saved, DatabaseEvents.configDirectory(), FileWatchEvents.files(), FileWatchEvents.watcher(), server,
                id -> server.execute(() -> {
                    var player = ONLINE.get(id);
                    if (player != null) player.session.bind();
                }));
    }

    /** 此时所有 ServerStartingEvent 订阅者已完成注册和资源装配，尚无需玩家连接。 */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    private static void ready(ServerStartedEvent event) {
        worldReady(event.getServer()::managedBlock);
    }

    @SubscribeEvent
    private static void login(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        UUID id = player.getUUID();
        var session = connectPlayer(id,
                part -> PacketDistributor.sendToPlayer(player, new DatabaseEvents.Payload(part)), player.serverLevel().getServer());
        var old = ONLINE.put(id, new Connected(player.connection.getConnection(), session));
        if (old != null) old.session.close();
        loginPlayer(id);
    }

    @SubscribeEvent
    private static void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        var online = ONLINE.get(player.getUUID());
        if (online != null && online.connection == player.connection.getConnection()) {
            ONLINE.remove(player.getUUID());
            online.session.close();
            disconnectPlayer(player.getUUID());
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
        try {
            stopServer(event.getServer()::managedBlock);
        } catch (CompletionException failure) {
            // 所有表已完成收尾。仍需让游戏保存其余账号与失败树的上一份有效快照。
            System.getLogger(ServerDatabaseEvents.class.getName()).log(System.Logger.Level.ERROR,
                    "部分存储未能完成关服保存，详情见各存储异常", failure);
        }
    }
}

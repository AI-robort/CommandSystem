package org.blackhuhu.commandsystem.event.data_base;

import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.GameShuttingDownEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;
import org.blackhuhu.commandsystem.database.network.ClientDatabaseSession;
import org.blackhuhu.commandsystem.database.network.ServerDatabaseSession;
import org.blackhuhu.commandsystem.register_list.DatabasePayloadRegister.Payload;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.UUID;

/** 连接对象仅用于识别真实玩家，账号 UUID 留在服务端。 */
@EventBusSubscriber(modid = Commandsystem.MODID)
public final class DatabaseConnections {
    private static final Map<Connection, ServerDatabaseSession> online = new IdentityHashMap<>();

    private DatabaseConnections() {}

    @SubscribeEvent(priority = EventPriority.HIGH)
    private static void login(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        var id = player.getUUID();
        online.values().removeIf(old -> {
            if (!old.player().equals(id)) return false;
            old.close();
            return true;
        });
        var connection = player.connection.getConnection();
        var channel = new ServerDatabaseSession(id, player.server, connection::isConnected,
                part -> PacketDistributor.sendToPlayer(player, new Payload(part)));
        online.put(connection, channel);
        // 只握手建立本次连接的请求通道。未绑定玩家不创建、同步或恢复账号。
        channel.bind();
    }

    static void switched(UUID player) {
        for (var channel : online.values()) if (channel.player().equals(player)) channel.bind();
    }

    /** 只在对应端主线程核对当前绑定，不向客户端交付服务端账号标识。 */
    public static long generation(Connection source) {
        var channel = online.get(source);
        return channel == null ? 0 : channel.generation();
    }

    public static void receive(Connection source, Part part) {
        var channel = online.get(source);
        if (channel != null) channel.receive(part);
    }

    @SubscribeEvent
    private static void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        var channel = online.remove(player.connection.getConnection());
        if (channel != null) channel.close();
    }

    @SubscribeEvent
    private static void tick(ServerTickEvent.Post event) {
        online.entrySet().removeIf(entry -> {
            var channel = entry.getValue();
            channel.tick();
            return !entry.getKey().isConnected();
        });
    }

    static void close() {
        online.values().forEach(ServerDatabaseSession::close);
        online.clear();
    }

    @EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
    public static final class Client {
        private static Connection connection;
        private static ClientDatabaseSession channel;
        private Client() {}

        public static long generation(Connection source) {
            return source == connection && channel != null ? channel.generation() : 0;
        }

        @SubscribeEvent(priority = EventPriority.HIGH)
        private static void login(ClientPlayerNetworkEvent.LoggingIn event) {
            close();
            connection = event.getConnection();
            channel = new ClientDatabaseSession(Minecraft.getInstance(), connection::isConnected,
                    part -> PacketDistributor.sendToServer(new Payload(part)), System::nanoTime, event.getPlayer().getUUID());
        }

        public static void receive(Connection source, Part part) {
            if (connection == source && channel != null) channel.receive(part);
        }

        @SubscribeEvent
        private static void tick(ClientTickEvent.Post event) {
            if (channel != null) channel.tick();
        }

        @SubscribeEvent
        private static void logout(ClientPlayerNetworkEvent.LoggingOut event) {
            if (event.getConnection() == null || connection == event.getConnection()) close();
        }

        // 后端排空之前先结束在途补取。关闭期间不会再有客户端 tick 来触发网络超时。
        @SubscribeEvent(priority = EventPriority.HIGHEST)
        private static void shutdown(GameShuttingDownEvent event) { close(); }

        private static void close() {
            if (channel != null) channel.close();
            channel = null;
            connection = null;
        }
    }
}

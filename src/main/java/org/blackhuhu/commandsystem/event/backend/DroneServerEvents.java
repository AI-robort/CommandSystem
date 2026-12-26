package org.blackhuhu.commandsystem.event.backend;

import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.subsystem.drone.DroneObservation;
import org.blackhuhu.commandsystem.event.data_base.DatabaseConnections;
import org.blackhuhu.commandsystem.register_list.DronePayloadRegister.Action;
import org.blackhuhu.commandsystem.register_list.DronePayloadRegister.Intent;
import org.blackhuhu.commandsystem.register_list.DronePayloadRegister.Reply;
import org.jetbrains.annotations.ApiStatus;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** 服务端登记每名实际玩家的观察来源。关闭完成前不将同一来源交给新会话。 */
@ApiStatus.Internal
@EventBusSubscriber(modid = Commandsystem.MODID)
public final class DroneServerEvents {
    private static final Map<UUID, DroneObservation> active = new HashMap<>();
    private static final Map<Connection, History> history = new IdentityHashMap<>();

    /** 只保留本连接获准恢复的区块中心，不接收或保存客户端眼位。 */
    private static final class History {
        final ServerPlayer player;
        final ServerLevel world;
        final long generation;
        long serial;
        ChunkPos approved;

        History(ServerPlayer player, long generation) {
            this.player = player;
            world = player.serverLevel();
            this.generation = generation;
        }

        boolean valid() {
            return player.isAlive() && !player.isRemoved() && !player.isChangingDimension()
                    && world == player.serverLevel();
        }
    }

    private DroneServerEvents() {}

    public static void receive(ServerPlayer player, Connection source, Intent intent) {
        if (source != player.connection.getConnection() || intent.id() <= 0 || intent.generation() <= 0
                || DatabaseConnections.generation(source) != intent.generation()) return;
        var current = active.get(player.getUUID());
        if (current != null && current.accepts(source, intent)) {
            current.receive(intent);
            return;
        }
        boolean open = intent.action() == Action.OPEN || intent.action() == Action.RESUME;
        if (!open && intent.action() != Action.CLOSE) return;
        var record = history.compute(source, (key, old) -> old != null && old.player == player && old.valid()
                && old.generation == intent.generation() ? old : new History(player, intent.generation()));
        long prior = record.serial;
        record.serial = Math.max(prior, intent.id());
        if (open && intent.step() == 0 && intent.id() > prior && current == null) {
            var saved = intent.action() == Action.RESUME ? record.approved : null;
            active.put(player.getUUID(), new DroneObservation(player, source, intent, saved, pos -> record.approved = pos));
            return;
        }
        String code = intent.action() == Action.CLOSE ? "CLOSED" : current == null ? "REAPPLY" : "BUSY";
        PacketDistributor.sendToPlayer(player, new Reply(intent.generation(), intent.id(), intent.step(), code,
                player.serverLevel().dimension().location(), player.chunkPosition()));
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    private static void tick(ServerTickEvent.Post event) {
        active.values().removeIf(DroneObservation::tick);
        history.entrySet().removeIf(entry -> entry.getValue().generation != DatabaseConnections.generation(entry.getKey())
                || !entry.getValue().valid());
    }

    /** 正常关服时先让已受理的申请及其释放完成，然后再停用系统指令。 */
    static void stop(MinecraftServer server) {
        if (!active.isEmpty()) {
            active.values().forEach(observation -> observation.close("DISCONNECTED"));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            server.managedBlock(() -> {
                active.values().removeIf(DroneObservation::tick);
                return active.isEmpty() || System.nanoTime() >= deadline;
            });
            active.clear();
        }
        history.clear();
    }
}

package org.blackhuhu.commandsystem.dashboard.drone;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.level.ChunkWatchEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.database.FileRoot;
import org.blackhuhu.commandsystem.api.database.terrain.TerrainView;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import static org.blackhuhu.commandsystem.dashboard.drone.DroneSignal.Action.*;
import static org.blackhuhu.commandsystem.subsystem.database.FileSystemModule.filesOf;

/**
 * 每个服务端连接一个观察中心。只替换发块和实体可见性的原点，
 * 玩家本体的位置、自然生成、碰撞和所在区域的原版玩家票保持不变。
 */
@EventBusSubscriber(modid = Commandsystem.MODID)
public final class DroneTracking {
    private static final Map<ServerPlayer, DroneTracking> ACTIVE = new ConcurrentHashMap<>();
    private static final TicketType<UUID> TICKET = TicketType.create("commandsystem:drone", UUID::compareTo);
    // 近处允许实体活动，模拟距离以外只达到原版发块所需的 BLOCK_TICKING。
    private static final int ENTITY_RADIUS = 2;
    private static final int BLOCK_RADIUS = 1;
    private static final int ADD_PER_TICK = 8;
    private final ServerPlayer player;
    private final ServerLevel level;
    private final FileRoot pack;
    private final Stamp stamp;
    private final TerrainView.Observation terrain;
    private final Map<ChunkPos, Integer> tickets = new HashMap<>();
    private final ArrayDeque<ChunkPos> waiting = new ArrayDeque<>();
    private DroneSignal target;
    private ChunkPos center;
    private Vec3 origin;
    private int simulation;
    private ChunkTrackingView desired;
    private boolean ready;
    private boolean refreshEntities = true;
    private int lastUpdate;
    private int pendingSince;

    private DroneTracking(ServerPlayer player, DroneSignal signal, FileRoot pack, TerrainView terrain) {
        this.player = player;
        this.level = player.serverLevel();
        this.pack = pack;
        stamp = pack.stamp();
        this.terrain = terrain.observe(player);
        target = signal;
        center = player.chunkPosition();
        origin = player.position();
        lastUpdate = pendingSince = player.server.getTickCount();
    }

    static void receive(ServerPlayer player, DroneSignal signal) {
        var current = ACTIVE.get(player);
        if (signal.action() == CLOSE) {
            if (current != null && current.target.session().equals(signal.session())) current.close(false);
            return;
        }
        if (signal.action() == READY || !player.isAlive() || player.isRemoved()
                || !Double.isFinite(signal.x()) || !Double.isFinite(signal.z())
                || !player.level().dimension().location().equals(signal.dimension())
                || !player.level().getWorldBorder().isWithinBounds(signal.x(), signal.z())) return;

        if (signal.action() == OPEN) {
            var server = DatabaseNetwork.server(player.server);
            var tag = server.accountTag(player.getUUID());
            if (current != null || tag == null || tag.epoch() != signal.epoch()
                    || !player.chunkPosition().equals(chunk(signal))) {
                player.connection.send(signal.with(CLOSE));
                return;
            }
            var db = server.forPlayer(player.getUUID());
            var pack = db.fileRoot(ControlPack.KEY);
            if (!pack.available() || filesOf(db).get(ControlPack.KEY, ControlPack.class).orElseThrow()
                    .currentKey().filter(signal.pack()::equals).isEmpty()) {
                player.connection.send(signal.with(CLOSE));
                return;
            }
            ACTIVE.put(player, new DroneTracking(player, signal, pack, db.get(TerrainView.KEY, TerrainView.class).orElseThrow()));
        } else if (current != null && current.target.session().equals(signal.session())
                && current.target.epoch() == signal.epoch() && current.target.pack().equals(signal.pack())) {
            // 同一 tick 只采用最后一次请求。移到新中心前，客户端不能改变视距、维度或账号。
            current.target = signal;
            current.lastUpdate = player.server.getTickCount();
        }
    }

    private static ChunkPos chunk(DroneSignal signal) {
        return new ChunkPos(BlockPos.containing(signal.x(), 0, signal.z()));
    }

    /** 在原版追踪更新和发包排序中使用。 */
    public static ChunkPos center(ServerPlayer player) {
        var view = ACTIVE.get(player);
        return view != null && player.level() == view.level ? view.center : player.chunkPosition();
    }

    /** 只参与实体的水平距离判断，不影响实体与玩家实际交互的距离。 */
    public static Vec3 origin(ServerPlayer player) {
        var view = ACTIVE.get(player);
        return view != null && player.level() == view.level ? view.origin : player.position();
    }

    private void remove(ChunkPos pos, int radius) {
        level.getChunkSource().removeRegionTicket(TICKET, pos, radius, player.getUUID());
    }

    private void close(boolean notify) {
        if (!ACTIVE.remove(player, this)) return;
        tickets.forEach(this::remove);
        tickets.clear();
        waiting.clear();
        terrain.close();
        if (notify && player.connection.isAcceptingMessages()) player.connection.send(target.with(CLOSE));
        if (!player.isRemoved() && player.level() == level && player.connection.isAcceptingMessages())
            level.getChunkSource().move(player);
    }

    private void updateTickets(ChunkPos next) {
        int radius = Mth.clamp(player.requestedViewDistance(), 2, player.server.getPlayerList().getViewDistance());
        var view = ChunkTrackingView.of(next, radius);
        int distance = player.server.getPlayerList().getSimulationDistance();
        if (!view.equals(desired) || distance != simulation) {
            desired = view;
            simulation = distance;
            var missing = new ArrayList<ChunkPos>();
            tickets.entrySet().removeIf(entry -> {
                var pos = entry.getKey();
                if (view.contains(pos) && entry.getValue() == ticketRadius(next, pos)) return false;
                remove(pos, entry.getValue());
                return true;
            });
            view.forEach(pos -> {
                if (!tickets.containsKey(pos) && level.getWorldBorder().isWithinBounds(pos)) missing.add(pos);
            });
            missing.sort(Comparator.comparingInt(pos -> pos.distanceSquared(next)));
            waiting.clear();
            waiting.addAll(missing);
        }
        for (int i = 0; i < ADD_PER_TICK && !waiting.isEmpty(); i++) {
            var pos = waiting.removeFirst();
            int ticket = ticketRadius(next, pos);
            level.getChunkSource().addRegionTicket(TICKET, pos, ticket, player.getUUID());
            tickets.put(pos, ticket);
        }
    }

    private int ticketRadius(ChunkPos center, ChunkPos pos) {
        return pos.getChessboardDistance(center) <= simulation ? ENTITY_RADIUS : BLOCK_RADIUS;
    }

    /** 远跳时先在后台准备落点，避免新区域还在生成就令原版丢弃已经显示的区块。 */
    private boolean canSend(ChunkPos pos) {
        var map = level.getChunkSource().chunkMap;
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++)
            if (map.getChunkToSend(ChunkPos.asLong(pos.x + x, pos.z + z)) == null) return false;
        return true;
    }

    private void tick() {
        int now = player.server.getTickCount();
        if (terrain.isClosed() || !player.isAlive() || now - lastUpdate > 200 || !stamp.same(pack.stamp())
                || !level.getWorldBorder().isWithinBounds(target.x(), target.z())) {
            close(true);
            return;
        }
        var next = chunk(target);
        updateTickets(next);
        if (ready && !center.equals(next)) {
            pendingSince = now;
            ready = false;
        }
        if (!ready && now - pendingSince > 600) {
            close(true);
            return;
        }
        if (!center.equals(next)) {
            if (!canSend(next)) return;
            center = next;
            refreshEntities = true;
        }
        if (origin.x != target.x() || origin.z != target.z()) {
            origin = new Vec3(target.x(), player.getY(), target.z());
            refreshEntities = true;
        }
    }

    @SubscribeEvent public static void beforeTick(ServerTickEvent.Pre event) {
        for (var view : ACTIVE.values()) if (view.player.server == event.getServer()) view.tick();
    }

    @SubscribeEvent public static void sent(ChunkWatchEvent.Sent event) {
        var view = ACTIVE.get(event.getPlayer());
        if (view != null) view.refreshEntities = true;
    }

    @SubscribeEvent public static void afterTick(ServerTickEvent.Post event) {
        for (var view : ACTIVE.values()) {
            if (view.player.server != event.getServer() || view.terrain.isClosed()) continue;
            if (view.refreshEntities) {
                view.refreshEntities = false;
                view.level.getChunkSource().move(view.player);
            }
            if (!view.ready && view.center.equals(chunk(view.target)) && view.terrain.request(view.center)) {
                view.ready = true;
                view.player.connection.send(view.target.with(READY));
            }
        }
    }

    @SubscribeEvent public static void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            var view = ACTIVE.get(player);
            if (view != null) view.close(false);
        }
    }

    @SubscribeEvent public static void stopping(ServerStoppingEvent event) {
        for (var view : ACTIVE.values()) if (view.player.server == event.getServer()) view.close(false);
    }
}

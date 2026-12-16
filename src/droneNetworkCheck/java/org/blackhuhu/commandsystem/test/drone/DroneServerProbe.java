package org.blackhuhu.commandsystem.test.drone;

import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.level.ChunkWatchEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.database.terrain.TerrainView;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.dashboard.drone.DroneTracking;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.UUID;

/** 仅在独立服运行。等待客户端主动移动观察中心，检查器不添加区块票或主动生成目标区域。 */
@EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.DEDICATED_SERVER)
public final class DroneServerProbe {
    private static final Path DIR = Path.of(System.getProperty("commandsystem.droneNetworkCheck"));
    private static final ChunkPos REMOTE = new ChunkPos(40, 0);
    private static final DronePairServer PAIR = Boolean.getBoolean("commandsystem.dronePair") ? new DronePairServer() : null;
    private static final java.util.Map<UUID, RemoteGameProbe> commands = new java.util.HashMap<>();
    private static Vec3 body;
    private static UUID cowId;
    private static int spawned, entered;
    private static boolean moved, returned, resumed, done, checkedPacks;
    private static TerrainView.Observation observation;

    static void log(String message) throws IOException {
        Files.writeString(DIR.resolve("server.txt"), message + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    @SubscribeEvent public static void sent(ChunkWatchEvent.Sent event) {
        if (PAIR != null) PAIR.sent(event.getPlayer(), event.getPos().x);
    }

    @SubscribeEvent public static void tracking(PlayerEvent.StartTracking event) {
        if (PAIR != null && event.getEntity() instanceof ServerPlayer player) PAIR.tracking(player, event.getTarget());
    }

    @SubscribeEvent public static void start(ServerStartedEvent event) throws IOException {
        var server = event.getServer();
        check(server.isDedicatedServer() && "127.0.0.1".equals(server.getLocalIp()), "测试服必须为本机独立服");
        check(server.overworld().getChunkSource().getChunkNow(REMOTE.x, REMOTE.z) == null, "远处区块已提前加载");
        if (PAIR != null) {
            for (var route : DroneRoute.values()) for (int site = 0; site <= 1; site++)
                check(server.overworld().getChunkSource().getChunkNow(route.center(site).x, 0) == null, "远端提前加载");
        }
        log("DEDICATED pid=" + ProcessHandle.current().pid() + " address=127.0.0.1:" + server.getPort()
                + " initialRemoteLoaded=false");
        Files.writeString(DIR.resolve("ready.txt"), Integer.toString(server.getPort()));
    }

    @SubscribeEvent public static void tick(ServerTickEvent.Post event) throws IOException {
        var server = event.getServer();
        if (Files.exists(DIR.resolve("stop")) || server.getTickCount() > 4200) {
            if (observation != null) observation.close();
            server.halt(false);
            return;
        }
        if (done || server.getPlayerList().getPlayerCount() == 0) return;
        try {
            if (!checkedPacks) {
                var database = DatabaseNetwork.server(server);
                var catalog = database.controlPacks();
                String key = "custom:ai_only";
                if (catalog.eligibility(key).isEmpty()) return;
                var player = server.getPlayerList().getPlayers().getFirst().getUUID();
                check(catalog instanceof org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ServerControlPackCatalog.WithBuild built
                        && built.buildRegistrations().stream().anyMatch(r -> r.side() == org.blackhuhu.commandsystem.util.Side.CLIENT
                        && r.required() && r.key().equals("gui") && r.requiredEntry().equals("drone")), "独立服缺少客户端声明");
                check(catalog.canSelectForPlayer(player, "resource:commandsystem:frontier")
                        && !catalog.canSelectForPlayer(player, key) && !catalog.canUseForAi("test", key), "选包资格不符");
                database.setAiControlPacks("test", java.util.Set.of(key));
                check(catalog.canUseForAi("test", key) && !catalog.canUseForAi("other", key), "AI 授权没有隔离");
                log("ELIGIBILITY clientMetadata=true playerFull=true playerAiOnly=false aiAllowed=true otherAi=false");
                checkedPacks = true;
            }
            boolean finished = true;
            for (var player : server.getPlayerList().getPlayers()) {
                var tag = DatabaseNetwork.server(server).accountTag(player.getUUID());
                if (tag == null) { finished = false; continue; }
                var probe = commands.computeIfAbsent(player.getUUID(), id -> new RemoteGameProbe(player, tag.account()));
                if (!probe.poll()) finished = false;
            }
            if (!finished) return;
            if (PAIR != null) done = PAIR.tick(server);
            else inspect(server, server.getPlayerList().getPlayers().getFirst());
        } catch (Throwable failure) {
            log("FAIL " + failure);
            done = true;
            server.halt(false);
        }
    }

    private static void inspect(MinecraftServer server, ServerPlayer player) throws IOException {
        var database = DatabaseNetwork.server(server);
        if (database.accountTag(player.getUUID()) == null) return;
        var db = database.forPlayer(player.getUUID());
        String pack = db.account().getString(ControlPack.ACCOUNT_FIELD);
        if (body == null) {
            check(!player.connection.getConnection().isMemoryConnection(), "没有通过真实网络连接");
            check(!player.getChunkTrackingView().contains(REMOTE), "本体已经可以看到远处");
            body = player.position();
            log("LOGIN tcp=true player=" + player.getUUID() + " body=" + body + " pack=" + pack);
        }
        if (entered != 0) check(body.distanceTo(player.position()) < 0.05, "玩家本体意外移动 " + player.position());
        var center = DroneTracking.center(player);
        boolean tracked = player.getChunkTrackingView().contains(REMOTE);
        var level = player.serverLevel();
        if (REMOTE.equals(center) && tracked) {
            if (observation == null)
                observation = db.get(TerrainView.KEY, TerrainView.class).orElseThrow().observe(player);
            if (!observation.request(REMOTE)) return;
            if (entered == 0) {
                int y = observation.surfaceY(648, 1).orElseThrow();
                var pos = new BlockPos(648, y, 1);
                check(level.setBlockAndUpdate(pos, Blocks.GOLD_BLOCK.defaultBlockState()), "标记方块没有放下");
                check(observation.surfaceY(648, 1).orElseThrow() == y + 1, "高度图未同步");
                var cow = EntityType.COW.create(level);
                cow.setNoAi(true);
                cow.setPersistenceRequired();
                cow.setCustomName(Component.literal("TCP probe"));
                cow.moveTo(648.5, y + 1, 1.5, 0, 0);
                cowId = cow.getUUID();
                check(level.addFreshEntity(cow), "没有生成测试牛");
                entered++;
                spawned = server.getTickCount();
                log("REMOTE center=" + center + " sent3x3=true block=" + pos + " cow=" + cowId);
            } else if (!moved && server.getTickCount() - spawned >= 35) {
                var cow = (Cow)level.getEntity(cowId);
                cow.moveTo(650.5, cow.getY(), 1.5, 0, 0);
                moved = true;
                log("ENTITY_UPDATE cow=" + cowId + " x=" + cow.getX());
            } else if (returned && !resumed) {
                resumed = true;
                log("RESUME center=" + center + " body=" + player.position());
            }
        } else if (moved && center.equals(player.chunkPosition()) && !tracked) {
            if (!returned) {
                check(observation.surfaceY(648, 1).isEmpty(), "离开后仍然能读远端地表");
                returned = true;
                log("RETURN center=" + center + " remoteTracked=false body=" + player.position());
            }
            if (resumed && "resource:commandsystem:skyline".equals(pack)) {
                observation.close();
                check(observation.isClosed(), "地形观察未关闭");
                log("SECOND_PACK " + pack);
                log("PASS");
                done = true;
            }
        }
    }
}

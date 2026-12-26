package org.blackhuhu.commandsystem.chunk;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.backend.ServerBackend;
import org.blackhuhu.commandsystem.database.ClientManager;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.blackhuhu.commandsystem.chunk.ChunkChecks.*;

@EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
public final class ChunkClientCheck {
    private static final String WORLD = "ChunkRequests";
    private static final boolean LANDSCAPE = Boolean.getBoolean("commandsystem.droneLandscape");
    private static final long START = System.nanoTime();
    private static boolean opening, leaving, finished;
    private static int round;
    private static CompletableFuture<Void> work;

    @SubscribeEvent
    private static void tick(ClientTickEvent.Post event) {
        if (finished) return;
        var mc = Minecraft.getInstance();
        try {
            check(System.nanoTime() - START < TimeUnit.MINUTES.toNanos(4), "client timeout " + round);
            if (leaving) {
                if (mc.level != null || mc.getSingleplayerServer() != null) return;
                leaving = false;
                opening = true;
                mc.createWorldOpenFlows().openWorld(WORLD, () -> fail(mc, new AssertionError("reopen failed")));
                return;
            }
            if (work != null) {
                if (!work.isDone()) return;
                work.join();
                work = null;
                if (LANDSCAPE || ++round == 3) {
                    finished = true;
                    log("PASS");
                    mc.stop();
                    return;
                }
                leaving = true;
                mc.level.disconnect();
                mc.disconnect(new TitleScreen());
                mc.setScreen(new TitleScreen());
                return;
            }
            if (!opening) {
                if (!(mc.screen instanceof TitleScreen) || mc.getOverlay() != null) return;
                opening = true;
                log("START client");
                var rules = new GameRules();
                rules.getRule(GameRules.RULE_SPAWN_CHUNK_RADIUS).set(0, null);
                var settings = new LevelSettings(WORLD, GameType.CREATIVE, false, Difficulty.PEACEFUL,
                        true, rules, WorldDataConfiguration.DEFAULT);
                mc.createWorldOpenFlows().createFreshLevel(WORLD, settings, new WorldOptions(100, false, false),
                        registries -> registries.registryOrThrow(Registries.WORLD_PRESET).getHolderOrThrow(
                                LANDSCAPE ? WorldPresets.NORMAL : WorldPresets.FLAT)
                                .value().createWorldDimensions(), mc.screen);
            } else if (mc.level != null && mc.player != null && mc.screen == null && mc.getSingleplayerServer() != null) {
                if (remote("terrain").getBridges().isEmpty()) return;
                var player = mc.player.getUUID();
                var server = mc.getSingleplayerServer();
                work = CompletableFuture.runAsync(() -> run(server, player), Thread::startVirtualThread);
            }
        } catch (Throwable failure) { fail(mc, failure); }
    }

    private static void fail(Minecraft mc, Throwable failure) {
        finished = true;
        failure.printStackTrace();
        log("FAIL " + round + " " + failure);
        mc.stop();
    }

    private static DataHandle remote(String key) { return ClientManager.getInstance().remote().getHandle(key, null); }
    private static DataHandle local() { return ClientManager.getInstance().call("terrain", null); }
    private static boolean inWorld(MinecraftServer server) {
        return game(server, () -> server.overworld().getChunkSource().getChunkNow(112, -82) != null);
    }

    private static void run(MinecraftServer server, UUID player) {
        if (LANDSCAPE) {
            select(remote("control_pack"));
            new DroneScenario(player).landscape(server);
            return;
        }
        if (round == 0) {
            check(read(remote("terrain")).values().isEmpty(), "guest read");
            var drone = new DroneScenario(player);
            drone.guest();
            check(ClientManager.getInstance().call("chunk_request", null).getBridges().isEmpty(), "local managed");
            check(remote("chunk_request").getBridges().isEmpty(), "remote managed");
            select(remote("control_pack"));
            drone.observe(server);
            check("FORBIDDEN".equals(error(waitFor(ServerBackend.getInstance().function(
                    (CallIdentity.PlayerIdentity) () -> player, request(player, "bad", "FULL", true, true, true))))),
                    "player ran system command");
            check(remote("terrain").getBridges().keySet().equals(java.util.Set.of("read", "visible")), "terrain write");
            check(!flag(status(player, "bad"), "active"), "rejected command created a request");
            var same = local();
            check(size(visible(same), "chunks") == 0, "initial state");
            ok(command(request(player, "load", "BLOCK_TICKING", true, false, false)));
            until("server loaded", () -> size(status(player, "load"), "ready") == 1);
            check(read(same).values().isEmpty() && read(remote("terrain")).values().isEmpty(), "hidden load exposed");
            ok(command(request(player, "stream", "FULL", false, false, true)));
            check(size(status(player, "stream"), "sent") == 0 && read(same).values().isEmpty(), "sync expanded visibility");
            log("Guest and system-only access, hidden force, sync without visibility");
            ok(command(request(player, "scout", "FULL", false, true, false)));
            until("local view dirty", () -> dirty(same, "visible"));
            check(size(visible(same), "chunks") == 1, "visible cell missing");
            until("client arrived", () -> flag(ok(read(same)), "loaded"));
            check(size(status(player, "stream"), "sent") == 1 && flag(ok(read(remote("terrain"))), "loaded"), "sync status");
            var mc = Minecraft.getInstance();
            check(game(mc, () -> mc.level.getChunkSource().getChunkNow(112, -82) == null), "recentered player cache");
            var before = number(ok(read(same)), "revision");
            var pos = new BlockPos(112 * 16 + 7, 113, -82 * 16 + 4);
            check(game(server, () -> server.overworld().setBlockAndUpdate(pos, Blocks.GLOWSTONE.defaultBlockState())), "block edit");
            until("light and block update", () -> dirty(same, "read") && number(ok(read(same)), "revision") > before);
            ok(command(request(player, "scout2", "FULL", false, true, false)));
            check(release(player, "scout") && flag(ok(read(same)), "loaded"), "lost overlapping sight");
            check(release(player, "scout2"), "release scout");
            until("client hidden", () -> read(same).values().isEmpty());
            check(inWorld(server), "hiding view unloaded a forced chunk");
            ok(command(request(player, "scout", "FULL", false, true, false)));
            until("client resync", () -> flag(ok(read(same)), "loaded"));
            log("Remote chunk outside player view, dirty after block change, two vision sources and revocation");
            String cells = java.util.stream.IntStream.range(0, 12)
                    .mapToObj(i -> "{\"x\":" + (112 + i % 4) + ",\"z\":" + (-82 + i / 4) + "}")
                    .collect(java.util.stream.Collectors.joining(","));
            var batch = request(player, "group", "FULL", true, true, true).replace(CELL + "," + CELL, cells);
            ok(command(batch));
            until("multi tick send", () -> size(status(player, "group"), "sent") == 12
                    && size(visible(same), "chunks") == 12);
            var last = new org.blackhuhu.commandsystem.util.data_object.DataObject(
                    java.util.Map.of("dimension", DIM, "x", 115L, "z", -80L));
            until("last of 12", () -> flag(ok(waitFor(same.get("read", last))), "loaded"));
            var empty = ok(command(request(player, "group", "FULL", true, true, true)
                    .replace(CELL + "," + CELL, "")));
            check(flag(empty, "active") && number(empty, "version") == 2, "empty batch lost source");
            until("other recipient retained", () -> size(visible(same), "chunks") == 1
                    && waitFor(same.get("read", last)).values().isEmpty() && flag(ok(read(same)), "loaded"));
            log("12 cross-view chunks cleared, active empty source retained alongside other owners");
        } else if (round == 1) {
            var bound = local();
            until("persistent ticket before first status", () -> inWorld(server));
            until("restored stream", () -> flag(ok(read(bound)), "loaded"));
            var empty = status(player, "group");
            check(flag(empty, "active") && number(empty, "version") == 2 && size(empty, "chunks") == 0
                    && size(empty, "ready") == 0 && size(empty, "sent") == 0, "empty source lost on restart");
            check(release(player, "group") && !flag(status(player, "group"), "active"), "empty batch release");
            log("World reopen restored active empty source with version 2, explicit release removed it");
            var drone = new DroneScenario(player);
            drone.reopened(server);
            until("drone releases only its own area", () -> size(visible(bound), "chunks") == 1);
            var old = remote("terrain");
            check(size(visible(old), "chunks") == 1 && "BLOCK_TICKING".equals(text(status(player, "load"), "level")),
                    "restored wrong request");
            drone.beforeReselect();
            log("World reopen restored force, level, coordinates and synchronization without resubmission");
            select(remote("control_pack"));
            check("REAPPLY".equals(error(read(old))), "old binding still valid");
            until("switched", () -> read(bound).values().isEmpty() && size(visible(bound), "chunks") == 0);
            check(!flag(status(player, "load"), "active") && inWorld(server), "old owner was deleted early or leaked");
            log("Switch clears client mirror, old account keeps its own force");
            drone.reselected(server);
            select(remote("control_pack"));
            until("evicted account released ticket", () -> !inWorld(server));
            check(size(visible(remote("terrain")), "chunks") == 0, "visibility after eviction");
            log("World limit 2 retired old account and removed its ticket");
        } else {
            check(!flag(status(player, "load"), "active") && size(visible(local()), "chunks") == 0, "leaked restored data");
            long now = game(server, server::getTickCount);
            until("restart ticks", () -> game(server, server::getTickCount) > now + 60);
            check(!inWorld(server), "retired owner restored");
            log("Second reopen did not revive retired account's force or visibility");
        }
    }
}

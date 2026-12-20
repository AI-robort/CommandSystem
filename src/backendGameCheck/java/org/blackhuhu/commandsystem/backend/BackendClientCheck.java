package org.blackhuhu.commandsystem.backend;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity.PlayerIdentity;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** 仅在专用开发客户端加载。两次进入同一个新世界，按帧推进，不阻塞游戏线程。 */
@EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
public final class BackendClientCheck {
    private static final String REPORT = System.getProperty("commandsystem.backendCheck");
    private static final String WORLD = "BackendCheck";
    private static final long START = System.nanoTime();
    private static volatile org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.ServerBackend previous;
    private static org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.ClientBackend client;
    private static volatile int logins;
    private static volatile Throwable failure;
    private static int step;
    private static CompletableFuture<DataObject> result;

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void login(PlayerEvent.PlayerLoggedInEvent event) {
        if (REPORT == null || !(event.getEntity() instanceof ServerPlayer)) return;
        try {
            var server = ServerBackend.getInstance();
            if (server == previous || server != ServerBackend.getInstance()) throw new AssertionError("服务端生命周期");
            previous = server;
            log("SERVER login " + ++logins);
        } catch (Throwable error) {
            failure = error;
        }
    }

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (REPORT == null || step < 0) return;
        var game = Minecraft.getInstance();
        try {
            if (failure != null) throw failure;
            if (System.nanoTime() - START > TimeUnit.MINUTES.toNanos(3))
                throw new AssertionError("timeout at step " + step + " screen " + game.screen);
            if (step == 0) {
                if (!(game.screen instanceof TitleScreen) || game.getOverlay() != null) return;
                step = 1;
                client = ClientBackend.getInstance();
                log("START");
                var rules = new GameRules();
                rules.getRule(GameRules.RULE_SPAWN_CHUNK_RADIUS).set(0, null);
                var settings = new LevelSettings(WORLD, GameType.CREATIVE, false, Difficulty.PEACEFUL,
                        true, rules, WorldDataConfiguration.DEFAULT);
                game.createWorldOpenFlows().createFreshLevel(WORLD, settings, new WorldOptions(100, false, false),
                        registries -> registries.registryOrThrow(Registries.WORLD_PRESET).getHolderOrThrow(WorldPresets.FLAT)
                                .value().createWorldDimensions(), game.screen);
                return;
            }
            if (step == 3) {
                if (game.getSingleplayerServer() != null || game.level != null) return;
                try {
                    ServerBackend.getInstance();
                    throw new AssertionError("退回标题界面后服务端入口仍可用");
                } catch (IllegalStateException expected) {
                    log("SERVER unavailable between worlds");
                }
                step = 4;
                game.createWorldOpenFlows().openWorld(WORLD, () -> failure = new AssertionError("无法重进世界"));
                return;
            }
            if (game.player == null || game.level == null || game.screen != null) return;
            if (client != ClientBackend.getInstance()) throw new AssertionError("客户端入口发生变化");
            UUID current = game.player.getUUID();
            if (step == 1 || step == 4) {
                result = client.function((PlayerIdentity) () -> current, "probe local").toCompletableFuture();
                step++;
                return;
            }
            if (!result.isDone()) return;
            var reply = result.join();
            if (reply.get("errorCode").isPresent())
                throw new AssertionError("指令错误 " + reply.get("errorCode").orElseThrow().toJava(String.class));
            if (reply.get("slot").orElseThrow().toJava(Long.class) != 2L || reply.get("server").isEmpty()
                    || !reply.get("player").orElseThrow().toJava(String.class).equals(current.toString()))
                throw new AssertionError("跨端结果错误");
            log("Client root -> server inspect -> client focus -> local child, verified player and slot");
            if (step == 2) {
                step = 3;
                game.level.disconnect();
                game.disconnect(new TitleScreen());
                game.setScreen(new TitleScreen());
            } else {
                if (logins != 2) throw new AssertionError("重连次数错误");
                finish(game, "PASS");
            }
        } catch (Throwable error) {
            error.printStackTrace();
            finish(game, "FAIL step " + step + " " + error);
        }
    }

    private static void finish(Minecraft game, String message) {
        step = -1;
        log(message);
        game.stop();
    }

    private static synchronized void log(String line) {
        try {
            Files.writeString(Path.of(REPORT), line + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }
}

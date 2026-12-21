package org.blackhuhu.commandsystem.database;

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
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity.SystemIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** 仅在专用开发客户端加载。两次进入同一个新世界，按帧推进，不阻塞游戏线程。 */
@EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
public final class DatabaseClientCheck {
    private static final String REPORT = System.getProperty("commandsystem.databaseCheck");
    private static final String WORLD = "DatabaseCheck";
    private static final long START = System.nanoTime();
    private static volatile UUID account;
    private static volatile org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.ServerAccountManager previousServer;
    private static org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.ClientManager firstClient;
    private static volatile int logins;
    private static volatile Throwable failure;
    private static volatile CompletableFuture<DataObject> serverBake;
    private static volatile CompletableFuture<Void> serverFile;
    private static CompletableFuture<Void> clientFile;
    private static CompletableFuture<Void> reload;
    private static final String STOP_CHECK = "test:async_stop";
    private static int stopped;

    private static final class ClientStop extends TestCounter {
        @Override public CompletableFuture<Void> stop() {
            var done = new CompletableFuture<Void>();
            Minecraft.getInstance().tell(() -> {
                stopped++;
                done.complete(null);
            });
            return done.orTimeout(5, TimeUnit.SECONDS);
        }

        @Override public void save(Writer output) {
            output.config("stop.json", value(stopped));
        }
    }
    private static int frames;
    private static int step;
    private static DataHandle handle;
    private static CompletableFuture<DataObject> result;

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void login(PlayerEvent.PlayerLoggedInEvent event) {
        if (REPORT == null || !(event.getEntity() instanceof ServerPlayer player)) return;
        try {
            var server = ServerAccountManager.getInstance();
            if (server == previousServer || server != ServerAccountManager.getInstance())
                throw new AssertionError("服务端管理器没有按本次存档生命周期唯一创建");
            previousServer = server;
            var current = server.getAccountUuid(player::getUUID);
            if (account != null && !account.equals(current)) throw new AssertionError("世界重载后玩家账号变化");
            account = current;
            StorageStartupGameCheck.login(current, logins);
            if (logins == 1) log("STARTUP restored original account before login, online=0, peer initialized");
            serverFile = FileModuleGameCheck.server(player::getUUID);
            serverBake = server.call(new SystemIdentity() {}, "test:server_bake", null)
                    .get("result", null).toCompletableFuture();
            log("SERVER login " + ++logins + " account restored=" + (logins == 2));
        } catch (Throwable error) {
            failure = error;
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void render(RenderGuiEvent.Post event) {
        if (REPORT != null && TestCounter.warmups.get() == 1 && !TestCounter.slow.isDone() && ++frames == 5) {
            TestCounter.slow.complete(TestCounter.value(5));
            log("HUD rendered 5 frames with a pending system bake");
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
                if (reload == null) {
                    FileModuleGameCheck.title(false);
                    reload = game.reloadResourcePacks();
                    return;
                }
                if (!reload.isDone()) return;
                reload.join();
                FileModuleGameCheck.title(true);
                log("BUILD before login, one Config per load, reload restored CSS and preserved edited HTML");
                step = 1;
                firstClient = ClientManager.getInstance();
                firstClient.registerFactory(STOP_CHECK, ClientStop::new);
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
            if (step == 7) {
                if (game.getSingleplayerServer() != null || game.level != null) return;
                try {
                    ServerAccountManager.getInstance();
                    throw new AssertionError("退出世界后仍能取得旧服务端管理器");
                } catch (IllegalStateException expected) {
                    log("SERVER manager unavailable between worlds");
                }
                step = 8;
                game.createWorldOpenFlows().openWorld(WORLD, () -> failure = new AssertionError("未能打开测试世界"));
                return;
            }
            if (game.level == null || game.player == null || game.screen != null || frames < 5) return;
            var client = ClientManager.getInstance();
            if (client != firstClient) throw new AssertionError("切换世界时客户端管理器被替换");
            if (step == 1 || step == 8) {
                if (serverBake == null || !serverBake.isDone()) return;
                if (serverBake.join().get("number").orElseThrow().toJava(Long.class) != 7L
                        || TestCounter.serverWarmups.get() != 1)
                    throw new AssertionError("内置服务端烘焙结果错误或重进世界后重复计算");
                if (step == 8) log("BAKE server result 7 restored after world reload without recomputing");
                handle = client.remote().getHandle("test:counter", null);
                if (handle.getBridges().isEmpty()) return;
                clientFile = FileModuleGameCheck.client().thenCompose(done -> ControlPackGameCheck.client(logins))
                        .thenCompose(done -> client.getSystemAccount().getDataStorage(STOP_CHECK))
                        .thenAccept(storage -> {}).toCompletableFuture();
                result = handle.get("read", null).toCompletableFuture();
                step++;
                return;
            }
            if (!result.isDone()) return;
            if (step == 2 || step == 9) {
                if (!clientFile.isDone() || !serverFile.isDone()) return;
                clientFile.join();
                serverFile.join();
                log("FILES root_file loaded client and server modules for login " + logins);
                if (logins == 1) log("BUILD copied starter and addoncheck, local UI and server tech read, probe kept resource-only");
                log("PACK local GUI, client fallback, remote server key and client .csb readback for login " + logins);
            }
            long number = result.join().get("number").orElseThrow(() ->
                    new AssertionError("remote result " + result.join().values().keySet())).toJava(Long.class);
            switch (step) {
                case 2 -> {
                    if (number != 0 || logins != 1) throw new AssertionError("初始值或登录次数错误");
                    result = handle.get("add", null).toCompletableFuture();
                    step = 3;
                }
                case 3 -> {
                    if (number != 1) throw new AssertionError("写入失败");
                    if (!handle.getBridges().get("read").getDirtyMark().getAsBoolean()) return;
                    log("REMOTE write committed and dirty notification received");
                    result = handle.get("read", null).toCompletableFuture();
                    step = 4;
                }
                case 4 -> {
                    if (number != 1 || handle.getBridges().get("read").getDirtyMark().getAsBoolean())
                        throw new AssertionError("跨端重新读取失败");
                    result = ClientManager.getInstance().call("test:counter", null).get("read", null).toCompletableFuture();
                    step = 5;
                }
                case 5 -> {
                    if (number != 0) throw new AssertionError("客户端与服务端使用了相同实例");
                    log("LOCAL independent table, remote refresh clean");
                    result = client.call("test:config", null).get("add", null).toCompletableFuture();
                    step = 6;
                }
                case 6 -> {
                    if (number != 1) throw new AssertionError("客户端配置初次写入失败");
                    if (!client.getSystemAccount().release(STOP_CHECK) || stopped != 1)
                        throw new AssertionError("客户端释放没有等待异步停止");
                    log("STOP client main-thread callback before manual release");
                    serverBake = null;
                    step = 7;
                    game.level.disconnect();
                    game.disconnect(new TitleScreen());
                    game.setScreen(new TitleScreen());
                }
                case 9 -> {
                    if (number != 1 || logins != 2 || TestCounter.warmups.get() != 1)
                        throw new AssertionError("重进世界后玩家存储、会话或系统账号不符合预期");
                    log("STORAGE player counter restored from world data = " + number);
                    result = client.call("test:config", null).get("read", null).toCompletableFuture();
                    step = 10;
                }
                case 10 -> {
                    if (number != 1) throw new AssertionError("新连接未恢复上次会话的客户端配置");
                    log("CONFIG client counter restored from JSON = " + number);
                    log("MANAGERS same client, new server and fresh remote session after world reload");
                    closeWithPendingWrite(game);
                }
            }
        } catch (Throwable error) {
            error.printStackTrace();
            finish(game, "FAIL step " + step + " " + error);
        }
    }

    private static void closeWithPendingWrite(Minecraft game) {
        var client = ClientManager.getInstance();
        client.registerHandle("test:exit", (table, key, request) -> {
            var target = table.bridges("test:config", TestCounter.Config.class);
            return table.handle(Map.of("last", target.write((counter, input) -> {
                var commit = new CompletableFuture<Supplier<DataObject>>();
                game.tell(() -> counter.add(input).thenAccept(commit::complete));
                return commit.orTimeout(10, TimeUnit.SECONDS);
            }, () -> true, ignored -> true)));
        });
        var pending = client.call("test:exit", null).get("last", null).toCompletableFuture();
        if (pending.isDone()) throw new AssertionError("退出前任务不应已经完成");
        step = -1;
        game.stop();
        if (stopped != 2) throw new AssertionError("客户端退出没有等待重建实例停止");
        log("STOP client main-thread callback before shutdown save");
        if (!pending.isDone() || pending.join().get("number").orElseThrow().toJava(Long.class) != 2L)
            throw new AssertionError("客户端退出未执行最后一个主线程提交");
        log("CONFIG client shutdown completed a queued main-thread write = 2");
        log("PASS");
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

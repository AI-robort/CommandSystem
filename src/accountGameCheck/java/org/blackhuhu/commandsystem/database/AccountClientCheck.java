package org.blackhuhu.commandsystem.database;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.database.storage.StartupPlan;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity.SystemIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity.PlayerIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.PermissionBridge;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.blackhuhu.commandsystem.database.AccountGameProbe.*;

/** 真实连接及独立世界，游戏主线程只推进阶段，不等待异步桥。 */
@EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
public final class AccountClientCheck {
    private static final String REPORT = System.getProperty("commandsystem.accountCheck");
    private static final String WORLD = "AccountCheck";
    private static final long START = System.nanoTime();
    private static final UUID OTHER = UUID.randomUUID();
    private static final SystemIdentity SYSTEM = new SystemIdentity() {};
    private static UUID original, second, system;
    private static int step;
    private static Throwable failure;
    private static CompletableFuture<?> work;
    private static PermissionBridge read;
    private static PermissionBridge watched;
    private static long changedAt;
    private static DataHandle handle;
    private static final String OP = "read";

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
            if (work != null) {
                if (!work.isDone()) return;
                work.join();
                work = null;
            }
            if (step == 7) {
                if (game.getSingleplayerServer() != null || game.level != null) return;
                check(stops.get() >= 3 && !wrongThread, "关服未通知全部账号任务或线程错误");
                step = 8;
                game.createWorldOpenFlows().openWorld(WORLD, () -> failure = new AssertionError("无法重进世界"));
                return;
            }
            if (game.player == null || game.level == null || game.screen != null || game.getSingleplayerServer() == null) return;
            UUID uuid = game.player.getUUID();
            PlayerIdentity player = () -> uuid;
            var client = ClientManager.getInstance();
            var host = game.getSingleplayerServer();
            if (step == 1) {
                handle = client.remote().getHandle(KEY, null);
                if (handle.getBridges().isEmpty()) return;
                work = handle.get(OP, null).thenCompose(answer -> {
                    check(answer.values().isEmpty(), "未建号时读取到私有记录");
                    return provision(uuid);
                }).toCompletableFuture();
                step = 20;
                return;
            }
            if (step == 20 && !handle.getBridges().get(OP).getDirtyMark().getAsBoolean()) return;
            if (step == 20 || step == 8) {
                handle = client.remote().getHandle(KEY, null);
                if (handle.getBridges().isEmpty()) return;
                read = handle.getBridges().get(OP);
                boolean again = step == 8;
                if (again && starts.get() == 0) return;
                check(client.getPlayerAccount().getAccount() == null, "客户端取得服务端账号");
                work = read.prepare().thenCompose(none -> read.call(null)).thenAccept(answer -> {
                    check(value(answer) == (again ? 41 : 0) && !flag(answer, "system"), "跨端读取或重进数据错误");
                    check(flag(answer, "stopped") == again, "未恢复关服停止时提交的子项");
                }).toCompletableFuture();
                step = again ? 9 : 2;
                return;
            }
            if (step == 2) {
                log("Fresh world, player mirror and remote prepare verified");
                Path source = Path.of("watch-source.txt").toAbsolutePath();
                Files.writeString(source, "before");
                watched = client.getPlayerAccount().bridges(KEY, AccountGameProbe.class)
                        .source(source).wrap("value", () -> true);
                work = watched.call(null).thenAccept(answer -> {
                    check(value(answer) == 0 && !watched.getDirtyMark().getAsBoolean(), "文件初读失败");
                    try { Files.writeString(source, "after"); }
                    catch (IOException failure) { throw new UncheckedIOException(failure); }
                }).toCompletableFuture();
                changedAt = System.nanoTime();
                step = 11;
                return;
            }
            if (step == 11) {
                if (!watched.getDirtyMark().getAsBoolean()) {
                    check(System.nanoTime() - changedAt < TimeUnit.SECONDS.toNanos(12), "公共文件监听没有置脏");
                    return;
                }
                log("Shared file watcher marked the local permission bridge dirty");
                work = handle.get("write", number(41)).thenCompose(answer -> {
                    check(value(answer) == 41, "写入失败");
                    return handle.get("echo", new org.blackhuhu.commandsystem.util.data_object.DataObject(
                            java.util.Map.of("bytes", new byte[96000])));
                }).thenAccept(answer -> check(answer.get("bytes").orElseThrow().toJava(byte[].class).length == 96000,
                        "跨端分段数据错误")).toCompletableFuture();
                step = 3;
                return;
            }
            if (step == 3) {
                if (!read.getDirtyMark().getAsBoolean()) return;
                work = read.call(null).thenAccept(answer -> check(value(answer) == 41, "脏标记刷新结果错误")).toCompletableFuture();
                step = 4;
                return;
            }
            if (step == 4) {
                check(!read.getDirtyMark().getAsBoolean(), "刷新后未置净");
                log("Dirty notification, write/read 41, 96 KB segmented echo verified");
                changedAt = System.nanoTime();
                work = CompletableFuture.runAsync(() ->
                        ServerAccountManager.getInstance().getSystemAccount().markSharedDirty(KEY), host);
                step = 12;
                return;
            }
            if (step == 12) {
                if (!read.getDirtyMark().getAsBoolean()) {
                    check(System.nanoTime() - changedAt < TimeUnit.SECONDS.toNanos(12), "公共变更没有传到玩家镜像桥");
                    return;
                }
                work = read.call(null).thenAccept(answer ->
                        check(value(answer) == 41, "公共变更不应改写玩家数据")).toCompletableFuture();
                step = 13;
                return;
            }
            if (step == 13) {
                check(!read.getDirtyMark().getAsBoolean(), "跨端公共变更刷新后未置净");
                log("Server shared change reached player mirror, refresh cleared dirty mark, account value remained 41");
                work = CompletableFuture.runAsync(() -> {
                    var manager = ServerAccountManager.getInstance();
                    original = manager.getAccountUuid(player);
                    system = manager.getSystemAccount().getAccount();
                    check(manager.createAccount(() -> OTHER), "不能创建第二账号");
                    second = manager.getAccountUuid(() -> OTHER);
                }, host).thenCompose(v -> {
                    var manager = ServerAccountManager.getInstance();
                    var table = manager.getSystemAccount();
                    return manager.call(SYSTEM, KEY, null).get("write", number(17))
                            .thenCompose(a -> table.getDataStorage(StartupPlan.KEY)).thenCompose(storage ->
                                    table.getDataNode(StartupPlan.KEY).thenAccept(node ->
                                            check(((StartupPlan) storage).require(node, original, KEY), "启动清单登记失败")));
                }).thenRunAsync(() -> {
                    check(ServerAccountManager.getInstance().setAccount(player, second), "第一次切号失败");
                }, host);
                step = 5;
                return;
            }
            if (step == 5) {
                if (!read.getDirtyMark().getAsBoolean()) return;
                var old = read;
                handle = client.remote().getHandle(KEY, null);
                read = handle.getBridges().get(OP);
                work = old.call(null).thenCompose(error -> {
                    check("REAPPLY".equals(error.get("errorCode").orElseThrow().toJava(String.class)), "原桥未失效");
                    return read.call(null);
                }).thenCompose(answer -> {
                    check(value(answer) == 0, "新账号读到了原账号数据");
                    return handle.get("write", number(19));
                }).thenCompose(answer -> read.call(null)).thenAccept(answer ->
                        check(value(answer) == 19, "第二账号写入失败")).toCompletableFuture().thenRunAsync(() -> {
                    var manager = ServerAccountManager.getInstance();
                    check(manager.setAccount(player, original), "切回原账号失败");
                    manager.save();
                }, host);
                step = 6;
                return;
            }
            if (step == 6) {
                if (!read.getDirtyMark().getAsBoolean()) return;
                log("Switched 41 -> 19 -> original, previous bridge returned REAPPLY");
                step = 7;
                game.level.disconnect();
                game.disconnect(new TitleScreen());
                game.setScreen(new TitleScreen());
                return;
            }
            if (step == 9) {
                var db = ServerAccountManager.getInstance();
                check(db.getAccountUuid(player).equals(original) && db.getSystemAccount().getAccount().equals(system)
                        && db.getAccountUuid(() -> OTHER).equals(second), "玩家映射或系统账号改变");
                check(starts.get() == 1 && !wrongThread, "启动清单未在主线程恢复一次");
                work = db.call((PlayerIdentity) () -> OTHER, KEY, null).get(OP, null).thenCompose(answer -> {
                    check(value(answer) == 19, "其他账号未恢复");
                    return db.call(SYSTEM, KEY, null).get(OP, null);
                }).thenAccept(answer -> check(value(answer) == 17 && flag(answer, "system"), "系统账号未恢复")).toCompletableFuture();
                step = 10;
                return;
            }
            log("World reopened, stable UUIDs, isolated values 41/19/17, final stop snapshots and one offline startup verified");
            finish(game, "PASS");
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

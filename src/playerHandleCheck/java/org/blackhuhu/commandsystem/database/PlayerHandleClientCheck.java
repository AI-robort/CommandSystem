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
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity.PlayerIdentity;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** 真实玩家验收。业务只使用管理器签发的句柄，唯一的状态查询是句柄所授桥的脏标记。 */
@EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
public final class PlayerHandleClientCheck {
    private static final String REPORT = System.getProperty("commandsystem.playerHandleCheck");
    private static final String WORLD = "PlayerHandles";
    private static final String PROFILE = "test:profile/root";
    private static final String MODEL = "test:watched-model";
    private static final String NOTE = "test:local-note";
    private static final Path SOURCE = Path.of("watch-source.txt");
    private static final long START = System.nanoTime();

    private enum Step {
        TITLE, LOGIN, GUEST_PAGE, PROVISIONED, BOUND, BUILD, RELOAD, RELOADED, PROFILE, FILE, LOCAL_REFRESH, PRIVATE_CHANGE, SHARED_CHANGE,
        LUA, MODEL, LEAVE, RECONNECT, CLEARED, DONE, VERIFIED, EXIT
    }

    private static Step step = Step.TITLE;
    private static DataHandle local, writer, reader, note;
    private static HtmlQueryScenario html;
    private static WatchedModelScenario model;
    private static BuildHandleScenario files;
    private static LuaHandleScenario localLua, serverLua;
    private static boolean cleared;
    private static CompletableFuture<?> work;
    private static Throwable failure;

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (REPORT == null || step == Step.EXIT) return;
        var game = Minecraft.getInstance();
        try {
            if (failure != null) throw failure;
            check(System.nanoTime() - START < TimeUnit.MINUTES.toNanos(3), "timeout at " + step);
            if (work != null) {
                if (!work.isDone()) return;
                work.join();
                work = null;
            }
            if (step == Step.TITLE) {
                if (!(game.screen instanceof TitleScreen) || game.getOverlay() != null) return;
                step = Step.LOGIN;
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
            if (step == Step.LEAVE) {
                if (game.level != null || game.getSingleplayerServer() != null) return;
                step = cleared ? Step.CLEARED : Step.RECONNECT;
                game.createWorldOpenFlows().openWorld(WORLD, () -> failure = new AssertionError("无法重进测试世界"));
                return;
            }
            if (game.player == null || game.level == null || game.screen != null) return;
            var client = ClientManager.getInstance();
            switch (step) {
                case LOGIN -> {
                    reader = client.remote().getHandle(PROFILE, data("viewOnly", true));
                    if (!ok(reader)) return;
                    var shared = client.remote().getHandle(MODEL, null);
                    check(!ok(client.remote().getHandle("test:provision", null)), "玩家获得测试管理员权限");
                    work = reader.get("read", null).thenCompose(answer -> {
                        check(answer.values().isEmpty() && !dirty(reader), "登录时自动获得私有账号");
                        return shared.get("read", null);
                    }).thenAccept(answer -> {
                        check(answer.get("checks").isPresent() && !dirty(shared), "没有账号时不能读取公共烘焙数据");
                    }).toCompletableFuture();
                    html = new HtmlQueryScenario();
                    step = Step.GUEST_PAGE;
                }
                case GUEST_PAGE -> {
                    if (!html.guest()) return;
                    work = AccountGameProbe.provision(game.player.getUUID()).toCompletableFuture();
                    step = Step.PROVISIONED;
                }
                case PROVISIONED -> {
                    if (!dirty(reader) || !html.member()) return;
                    html = null;
                    log("HTML onload: db.read and db.remote, same page and Lua Ref across first account, four exact loads, old branch detached");
                    work = reader.get("read", null).thenAccept(answer ->
                            check(error(answer, "REAPPLY"), "建号后旧读取未失效")).toCompletableFuture();
                    log("Guest login: empty private read, public model accessible, explicit provisioning refreshed the session");
                    step = Step.BOUND;
                }
                case BOUND -> {
                    writer = client.remote().getHandle(PROFILE, null);
                    if (!ok(writer)) return;
                    local = client.call(PROFILE, null);
                    reader = client.remote().getHandle(PROFILE, data("viewOnly", true));
                    check(ok(local) && ok(reader) && reader.getBridges().keySet().equals(Set.of("read")),
                            "没有正确签发只读句柄");
                    check(!ok(client.remote().getHandle(NOTE, null)), "本机文件句柄允许跨端申请");
                    check(!ok(client.remote().getHandle("file_web", data("root", "shared/test.lua"))), "文件网允许跨端申请");
                    check(!ok(client.remote().getHandle("get_build", data("key", "starter"))), "get_build 允许跨端申请");
                    check(!ok(client.remote().getHandle("commandsystem:gestures", data("build", "selector"))),
                            "手势句柄允许跨端申请");
                    check(!ok(client.remote().getHandle("lua_instance", data("path", "shared/test.lua"))), "LuaRef 允许跨端申请");
                    work = reader.get("write", data("value", 777L)).thenCompose(denied -> {
                        check(error(denied, "UNKNOWN_BRIDGE"), "只读句柄越权写入");
                        return local.get("write", data("value", 7L));
                    }).thenCompose(saved -> {
                        check(number(saved, "value") == 7, "本机写入失败");
                        return local.get("read", null);
                    }).thenCompose(answer -> {
                        check(number(answer, "value") == 7, "本机读取失败");
                        return reader.get("read", null);
                    }).thenAccept(answer -> {
                        check(number(answer, "value") == 0 && !answer.get("system").orElseThrow().toJava(Boolean.class),
                                "远端玩家读到了本机或系统数据");
                        check(!dirty(reader), "首次读取后仍为脏");
                    }).toCompletableFuture();
                    for (var key : Set.of("command_system", "resource")) {
                        String path = key.equals("resource") ? "commandsystem:defaults/build.json" : "build.json";
                        check(!ok(client.remote().getHandle(key, data("request", path))), "跨端取得文件句柄 " + key);
                    }
                    files = new BuildHandleScenario(client::call, true);
                    step = Step.BUILD;
                }
                case BUILD -> {
                    if (!files.tick()) return;
                    log("CLIENT shared assets build, starter=UI, ConfigWriter and bake used system handles, Lua read and refreshed");
                    files.installPack(game.getResourcePackRepository(), game.getResourcePackDirectory());
                    work = game.reloadResourcePacks();
                    step = Step.RELOAD;
                }
                case RELOAD -> {
                    files.afterReload();
                    step = Step.RELOADED;
                }
                case RELOADED -> {
                    if (!files.tick()) return;
                    log("Resource pack override reloaded, other side key hidden, request path preserved, user edit kept, CSS recovered");
                    log("file_web/read: aliases, cycles, scoped parents, shared refresh, removal, recovery and resource reload verified");
                    log("HTML FileRoot via file_web/get_build: templates, cyclic imports, CSS and Lua embedding and refresh verified");
                    log("Nested pack isolation, in-pack parent paths and custom in-memory resource parser verified");
                    log("get_control_build/read: unselected client account received empty objects for section and feature, side rejected");
                    log("get_build/read: client key isolation, direct root node, raw file, player identity, reload and dirty propagation");
                    log("commandsystem:gestures/resolve: client only, default input, independent edit and entry reload");
                    var id = game.player.getUUID();
                    localLua = new LuaHandleScenario(client::call, id);
                    serverLua = new LuaHandleScenario((key, input) ->
                            ServerAccountManager.getInstance().call((PlayerIdentity) () -> id, key, input), id);
                    work = localLua.run(null).thenRun(() -> serverLua.savePending(localLua));
                    step = Step.LUA;
                }
                case LUA -> {
                    log("ref.call completed 1024 async waits across 8 Refs on one VM, with targeted interrupt and separate integrated server VM");
                    log("Lua scheduler ran B second behind A with 100 pending frames on one available worker, maintained FIFO and isolated private updates");
                    log("Lua waiting frame resumed with 42 after a sibling updated the table, dirty notice, Java override, long-loop yield and cancellation verified");
                    log("Empty results, nil positions, async errors, pcall, shared rollback on error and budget exhaustion, UTF-8 verified");
                    log("Lua kernel reused an imported page across roots, switched code versions and rejected late replies");
                    log("Versioned Lua hosts exposed only annotated methods, with aliases, side filtering and non-callable groups");
                    log("Private Lua functions: per-Ref isolation, shared imports, public fallback, live replacement and revocation");
                    log("command.exec forwarded client to server to original client, validated server to client, restricted system to local calls");
                    log("lua_instance/read: HTML entry, script-only dependencies, exported functions, isolation and reload verified");
                    log("lua_instance/read: compiled code pages, aliases, cycle rejection, ID reuse, weak/strong retention, frame cancellation, dirty refresh");
                    log("Lua: deferred refresh on frame request, one dependency read, alias change, failed compile recovery, pending cancel and destroy");
                    log("Lua: superseded refresh retried, next change observed on the original Ref");
                    log("Lua: per-side lazy host binding, private key dirtiness, automatic retention with pending calls, concurrent cancel and destroy");
                    log("Lua public frame views: command context hidden, direct and nested command frame results rejected");
                    step = Step.PROFILE;
                }
                case PROFILE -> {
                    log("Local and remote profile handles isolated, read-only write denied, local-only remote application denied");
                    Files.writeString(SOURCE, "before");
                    note = client.call(NOTE, null);
                    check(ok(note), "本机文件句柄签发失败");
                    work = note.get("read", null).thenAccept(answer -> {
                        check(text(answer, "content").equals("before") && !dirty(note), "本机文件初读错误");
                        try { Files.writeString(SOURCE, "after"); }
                        catch (IOException error) { throw new UncheckedIOException(error); }
                    }).toCompletableFuture();
                    step = Step.FILE;
                }
                case FILE -> {
                    if (!dirty(note)) return;
                    work = note.get("read", null).thenAccept(answer ->
                            check(text(answer, "content").equals("after") && !dirty(note), "本机文件刷新失败"))
                            .toCompletableFuture();
                    step = Step.LOCAL_REFRESH;
                }
                case LOCAL_REFRESH -> {
                    log("Local note changed externally, dirty mark observed and cleared by handle read");
                    byte[] payload = new byte[96000];
                    Arrays.fill(payload, (byte) 73);
                    work = writer.get("echo", data("bytes", payload)).thenCompose(answer -> {
                        check(Arrays.equals(answer.get("bytes").orElseThrow().toJava(byte[].class), payload), "跨端分段错误");
                        return writer.get("write", data("value", 41L));
                    }).thenAccept(saved -> check(number(saved, "value") == 41, "玩家写入失败")).toCompletableFuture();
                    step = Step.PRIVATE_CHANGE;
                }
                case PRIVATE_CHANGE -> {
                    if (!dirty(reader)) return;
                    check(!dirty(local), "服务端私有更新污染了客户端本地桥");
                    work = reader.get("read", null).thenCompose(answer -> {
                        check(number(answer, "value") == 41 && !dirty(reader), "账号刷新失败");
                        log("Player write 41 notified a separately issued reader, 96 KB round trip verified");
                        return writer.get("rename", data("title", "updated"));
                    }).thenAccept(answer -> check(text(answer, "title").equals("updated"), "公共名称写入失败"))
                            .toCompletableFuture();
                    step = Step.SHARED_CHANGE;
                }
                case SHARED_CHANGE -> {
                    if (!dirty(reader)) return;
                    work = reader.get("read", null).thenCompose(answer -> {
                        check(number(answer, "value") == 41 && text(answer, "title").equals("updated") && !dirty(reader),
                                "公共名称未刷新或账号数据改变");
                        return local.get("read", null);
                    }).thenAccept(answer -> check(number(answer, "value") == 7 && text(answer, "title").equals("original"),
                            "逻辑客户端与服务端共享了私有或公共状态")).toCompletableFuture();
                    model = new WatchedModelScenario(() -> client.remote().getHandle(MODEL, null));
                    step = Step.MODEL;
                    log("Shared rename reached player reader without replacing account data");
                }
                case MODEL -> {
                    if (!model.tick()) return;
                    log("Remote read-only model: 5 checks, 4 writes, source edits, external product edit/delete, no self-trigger loop");
                    step = Step.LEAVE;
                    game.level.disconnect();
                    game.disconnect(new TitleScreen());
                    game.setScreen(new TitleScreen());
                }
                case RECONNECT -> {
                    files.revoked();
                    localLua.revoked();
                    var fresh = client.remote().getHandle(PROFILE, null);
                    if (!ok(fresh)) return;
                    var cached = client.remote().getHandle(MODEL, null);
                    check(ok(cached), "重连后未取得模型句柄");
                    work = reader.get("read", null).thenCompose(answer -> {
                        check(error(answer, "REAPPLY") && dirty(reader), "上次连接的授权仍然有效");
                        return fresh.get("read", null);
                    }).thenCompose(answer -> {
                        check(number(answer, "value") == 41 && answer.get("stopped").orElseThrow().toJava(Boolean.class),
                                "重进世界后未读回玩家存档或关服提交");
                        return cached.get("read", null);
                    }).thenAccept(answer -> check(text(answer, "content").equals("second-4") && number(answer, "writes") == 0
                            && number(answer, "checks") == 1, "重进世界后未复用有效成品")).toCompletableFuture();
                    work = work.thenRunAsync(() -> serverLua.restorePending(false), Thread::startVirtualThread);
                    step = Step.DONE;
                }
                case DONE -> {
                    log("Reconnect rejected old handle with REAPPLY, new handles recovered 41 and reused the cached model");
                    log("Reopened world: pending manual and automatic refs restored with frame IDs and private values, idle manual ref absent");
                    log("Reopened world: refreshed alias survived, rejected alias left no frame");
                    log("Reopened world ran a queued invocation once and did not replay a previously started host operation");
                    log("Restored Lua invocation did not inherit command privileges");
                    log("Restored Ref did not retain Java function bindings");
                    log("Lua stop checkpoint 42, per-page state and trailing nil restored from the world");
                    cleared = true;
                    step = Step.LEAVE;
                    game.level.disconnect();
                    game.disconnect(new TitleScreen());
                    game.setScreen(new TitleScreen());
                }
                case CLEARED -> {
                    if (!ok(client.remote().getHandle(PROFILE, null))) return;
                    work = CompletableFuture.runAsync(() -> serverLua.restorePending(true), Thread::startVirtualThread);
                    step = Step.VERIFIED;
                }
                case VERIFIED -> {
                    log("Second reopen: cancelled and destroyed Lua calls did not return");
                    log("Both reopens created a fresh server VM and isolated page closures");
                    finish(game, "PASS");
                }
                default -> throw new AssertionError(step);
            }
        } catch (Throwable error) {
            error.printStackTrace();
            finish(game, "FAIL " + step + " " + error);
        }
    }

    private static boolean ok(DataHandle handle) { return "200".equals(handle.key().orElseThrow()); }
    private static boolean dirty(DataHandle handle) { return handle.getBridges().get("read").getDirtyMark().getAsBoolean(); }
    private static DataObject data(String name, Object value) {
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of(name, value));
    }
    private static long number(DataObject data, String key) { return data.get(key).orElseThrow().toJava(Long.class); }
    private static String text(DataObject data, String key) { return data.get(key).orElseThrow().toJava(String.class); }
    private static boolean error(DataObject data, String expected) { return expected.equals(text(data, "errorCode")); }
    private static void check(boolean valid, String error) { if (!valid) throw new AssertionError(error); }

    private static void finish(Minecraft game, String message) {
        step = Step.EXIT;
        log(message);
        game.stop();
    }

    private static void log(String line) {
        try { Files.writeString(Path.of(REPORT), line + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND); }
        catch (IOException failure) { throw new UncheckedIOException(failure); }
    }
}

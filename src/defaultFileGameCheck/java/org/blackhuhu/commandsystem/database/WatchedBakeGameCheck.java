package org.blackhuhu.commandsystem.database;

import com.mojang.authlib.GameProfile;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.FakePlayerFactory;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity.PlayerIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity.SystemIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebImport;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** 专用测试服使用游戏本身的玩家登录流程取得身份，所有读取均经注册句柄。 */
@GameTestHolder
@PrefixGameTestTemplate(false)
public final class WatchedBakeGameCheck {
    private record Login(ServerPlayer player, EmbeddedChannel channel) implements AutoCloseable {
        DataHandle call(String key, DataObject data) {
            return ServerAccountManager.getInstance().call((PlayerIdentity) player::getUUID, key, data);
        }

        @Override public void close() {
            try { NeoForge.EVENT_BUS.post(new PlayerEvent.PlayerLoggedOutEvent(player)); }
            finally { channel.finishAndReleaseAll(); }
        }
    }

    private static Login login(GameTestHelper test, String name) {
        var player = FakePlayerFactory.get(test.getLevel(), new GameProfile(UUID.randomUUID(), name));
        // NeoForge 的 FakePlayer 默认共用 DUMMY_CONNECTION。每个测试玩家需要自己的连接身份。
        var connection = new Connection(PacketFlow.SERVERBOUND);
        var channel = new EmbeddedChannel(connection);
        try {
            player.connection = new ServerGamePacketListenerImpl(player.server, connection, player,
                    CommonListenerCookie.createInitial(player.getGameProfile(), false)) {
                @Override public void send(Packet<?> packet) {}
                @Override public void send(Packet<?> packet, PacketSendListener listener) {}
            };
            NeoForge.EVENT_BUS.post(new PlayerEvent.PlayerLoggedInEvent(player));
            return new Login(player, channel);
        } catch (RuntimeException | Error failure) {
            channel.finishAndReleaseAll();
            throw failure;
        }
    }

    private static DataObject result(DataHandle handle, String op, DataObject data) {
        return handle.get(op, data).toCompletableFuture().orTimeout(10, TimeUnit.SECONDS).join();
    }

    private static void provision(GameTestHelper test, Login login) {
        var gui = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("key", "starter"));
        var path = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("path", "shared/test.lua"));
        var guest = login.call("get_control_build", null);
        var shared = login.call("get_build", gui);
        var root = result(shared, "read", null).get("root").orElseThrow().toJava(FileWebImport.class);
        test.assertTrue(root.data().get("title").isPresent(), "没有账号时不能读取公共根清单");
        test.assertTrue(result(guest, "read", null).values().isEmpty()
                && result(login.call("get_control_build", gui), "read", null).values().isEmpty()
                && result(login.call("lua_instance", path), "read", null).values().isEmpty(), "未建号时取得了私有数据");
        test.assertTrue(login.call("test:provision", null).getBridges().isEmpty(), "玩家获得管理员测试入口");
        var admin = ServerAccountManager.getInstance().call(new SystemIdentity() {}, "test:provision", null);
        var input = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("player", login.player.getUUID()));
        test.assertTrue(result(admin, "create", input).get("created").orElseThrow().toJava(Boolean.class),
                "登录或公共读取创建了玩家账号");
        test.assertTrue(guest.getBridges().get("read").getDirtyMark().getAsBoolean()
                && shared.getBridges().get("read").getDirtyMark().getAsBoolean()
                && "REAPPLY".equals(result(guest, "read", null).get("errorCode").orElseThrow().toJava(String.class)),
                "显式建号没有撤销未绑定的访问权限");
        try { root.path(); throw new AssertionError("建号后旧文件网仍能访问"); }
        catch (IllegalStateException expected) { }
    }

    // 加速测试服约 4 秒就能推进 30000 tick。为多轮真实文件通知留出时间，各场景仍独立限制等待秒数。
    @GameTest(template = "village/plains/houses/plains_small_house_1", timeoutTicks = 120000)
    public static void watchBake(GameTestHelper test) {
        var primary = login(test, "HandleReader");
        boolean checkFiles = System.getProperty("commandsystem.playerHandleCheck") != null;
        var peer = checkFiles ? login(test, "OtherReader") : null;
        if (checkFiles) {
            provision(test, primary);
            provision(test, peer);
        }
        var files = checkFiles ? new BuildHandleScenario(primary::call, false) : null;
        if (files != null) files.secondPlayer(peer::call);
        var lua = checkFiles ? new LuaHandleScenario(primary::call, primary.player.getUUID()) : null;
        var otherLua = checkFiles ? new LuaHandleScenario(peer::call, peer.player.getUUID()) : null;
        var scripts = checkFiles ? lua.run(otherLua) : null;
        var scenario = new WatchedModelScenario(() ->
                primary.call("test:watched-model", null));
        var logout = new AtomicReference<CompletableFuture<Void>>();
        test.succeedWhen(() -> {
            try {
                if (files != null) {
                    test.assertTrue(scripts.isDone(), "等待 Lua 句柄");
                    scripts.join();
                    test.assertTrue(files.tick(), "等待服务端文件句柄");
                    if (!files.reloaded()) {
                        var server = test.getLevel().getServer();
                        var packs = server.getPackRepository();
                        files.installPack(packs, server.getWorldPath(LevelResource.DATAPACK_DIR));
                        server.reloadResources(packs.getSelectedIds()).join();
                        files.afterReload();
                    }
                    test.assertTrue(files.reloaded(), "等待新的服务端清单");
                }
                if (logout.get() == null) {
                    test.assertTrue(scenario.tick(), "等待注册句柄观察到最新成品");
                    if (files == null) primary.close();
                    else {
                        var server = test.getLevel().getServer();
                        logout.set(lua.disconnectDuringRefresh(otherLua,
                                () -> files.disconnectDuringLoad(primary::close, server)));
                    }
                }
                if (files != null) {
                    test.assertTrue(logout.get().isDone(), "等待建网中的账号退出");
                    try {
                        logout.get().join();
                        files.revoked();
                        lua.revoked();
                    }
                    finally { peer.close(); }
                }
                Files.writeString(Path.of("bake-watch-check.txt"),
                        (files == null ? "" : "Guest login: public graph, empty control build and Lua, explicit provisioning revoked guest access\n"
                                + "SERVER shared assets build, starter=tech, client selector hidden, legacy ignored, Lua read and refreshed\n"
                                + "Datapack reload picked the shared assets override, server path and refreshed config verified\n"
                                + "file_web/read: two players, aliases, cycles, scoped parents, shared refresh, removal, recovery, reload\n"
                                + "HTML FileRoot via file_web/get_build: templates, cyclic imports, CSS and Lua embedding, grants and refresh verified\n"
                                + "Nested pack isolation, in-pack parent paths and custom in-memory resource parser verified\n"
                                + "get_control_build/read: unselected server account received empty objects for section and feature, side rejected\n"
                                + "get_build/read: server key isolation, direct root node, raw file, player identity, reload and dirty propagation\n"
                                + "lua_instance/read: HTML entry, script-only dependencies, exported functions, isolation and reload verified\n"
                                + "lua_instance/read: two players with the same ID, private data, compiled imports, frame cancellation, hot reload and logout verified\n"
                                + "Lua: deferred refresh on frame request, one dependency read across accounts, alias change, failed compile recovery, pending cancel and destroy\n"
                                + "Lua: superseded refresh retried, next change observed, logout rejected the in-flight result\n"
                                + "ref.call completed 1024 async waits across 8 Refs on one VM, with per-account closure isolation and targeted interrupt\n"
                                + "Lua scheduler ran B second behind A with 100 pending frames on one available worker, maintained FIFO and isolated private updates\n"
                                + "Lua waiting frame resumed with 42 after a sibling updated the table, dirty notice, Java override, long-loop yield and cancellation verified\n"
                                + "Empty results, nil positions, async errors, pcall, shared rollback on error and budget exhaustion, UTF-8 verified\n"
                                + "Lua kernel reused an imported page across roots, switched code versions and rejected late replies\n"
                                + "Versioned Lua hosts exposed only annotated methods, with aliases, side filtering and non-callable groups\n"
                                + "Private Lua functions: per-Ref and account isolation, imported pages, live replacement during yield, public fallback and invalidation\n"
                                + "command.exec verified arguments, business errors, rejected opaque, unconvertible and imprecise fields\n"
                                + "command.exec verified async depth 32/33, 1024/1025 quota and closed parent\n"
                                + "command.exec verified player and system identities, rejected borrowed system Ref even in async error recovery, post-logout requests and late replies\n"
                                + "Lua: versioned lazy hosts, per-key dirty marks, retention with active calls, concurrent cancel and destroy verified\n"
                                + "Lua public frame views: command context hidden, direct and nested command frame results rejected\n"
                                + "Initiator disconnected during graph assembly, old result rejected with REAPPLY and second player completed\n")
                        + "PLAYER test:watched-model/read: source created, edited, product edited, deleted, timestamp only\n"
                        + "Checks=5 writes=4, no self-trigger loop\nPASS\n");
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        });
    }
}

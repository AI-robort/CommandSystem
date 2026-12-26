package org.blackhuhu.commandsystem.chunk;

import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.luaRef;
import org.blackhuhu.commandsystem.backend.ClientBackend;
import org.blackhuhu.commandsystem.database.ClientManager;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

import static org.blackhuhu.commandsystem.chunk.ChunkChecks.*;

/** 走客户端玩家指令、真实连接、服务端系统指令，以及两端只读地形句柄。 */
final class DroneScenario {
    private final UUID player;
    private final String key;
    private final Minecraft mc = Minecraft.getInstance();

    DroneScenario(UUID player) {
        this.player = player;
        key = "drone/" + player;
    }

    private CompletionStage<DataObject> submit(String text) {
        return ClientBackend.getInstance().function((CallIdentity.PlayerIdentity) () -> player, "drone " + text);
    }

    private DataObject run(String text) { return waitFor(submit(text)); }

    private static double coord(DataObject data, String key) {
        return data.get(key).orElseThrow().toJava(Double.class);
    }

    private static DataObject script(luaRef ref, String name) {
        return ok(waitFor(ref.call(name, List.of())).getFirst().toJava(DataObject.class));
    }

    void guest() {
        check("FORBIDDEN".equals(error(waitFor(ClientBackend.getInstance().function(SYSTEM, "drone enter")))), "system entered drone");
        check("NO_ACCOUNT".equals(error(run("enter"))), "unbound player entered drone");
        check(!flag(ok(run("exit")), "active"), "guest exit");
        check("NOT_ACTIVE".equals(error(run("move 0 1 0 150"))), "move without an active observation");
        check("NOT_ACTIVE".equals(error(run("rotate 12 0"))) && "NOT_ACTIVE".equals(error(run("look 0 60 50"))),
                "turn without an active observation");
        check("FORBIDDEN".equals(error(waitFor(ClientBackend.getInstance().function(SYSTEM, "drone rotate 0 -1 50")))),
                "system could rotate player's drone");
        check("NO_ACCOUNT".equals(error(command("chunk status {" + target(player, key) + "}"))), "drone created an account");
        log("Drone: guest rejected, no account creation, player-only entrance");
    }

    private static boolean facing(DataObject state, double yaw, double pitch) {
        return coord(state, "yaw") == yaw && coord(state, "pitch") == pitch;
    }

    private void turns(luaRef ref, DataObject initial, long areaVersion) {
        check(facing(initial, 180, 65), "initial orientation");
        check(flag(script(ref, "turn"), "accepted") && facing(ok(run("enter")), 195.5, 60), "relative Lua turn");
        check(flag(script(ref, "point"), "accepted") && facing(ok(run("enter")), 350, 20), "absolute Lua look");
        for (String bad : List.of("look 5 19", "look 6 91", "rotate 45 -1", "rotate NaN 2", "look 1e350 32",
                "rotate 21 2 -10", "look 0 90 0"))
            check("INVALID_ARGUMENT".equals(error(run(bad))), "accepted invalid rotation " + bad);
        check(facing(ok(run("enter")), 350, 20), "rejected turn changed pose");
        check(flag(script(ref, "shortArc"), "accepted"), "timed Lua look");
        until("rotation intermediate", () -> {
            var view = ok(run("enter"));
            double yaw = coord(view, "yaw"), pitch = coord(view, "pitch");
            check(yaw >= 350 || yaw <= 10, "look took the long path across zero");
            return pitch > 20 && pitch < 90;
        });
        until("short arc finished", () -> facing(ok(run("enter")), 10, 90));
        ok(run("rotate 15 -5 300"));
        ok(run("rotate 20 -5 300"));
        until("accumulated turns", () -> facing(ok(run("enter")), 45, 80));
        var after = ok(run("enter"));
        for (String key : List.of("x", "y", "z")) check(coord(initial, key) == coord(after, key), "turn moved " + key);
        check(number(status(player, key), "version") == areaVersion, "rotation resubmitted chunks");
        check(game(mc, () -> mc.getCameraEntity() == mc.player && mc.screen == null), "rotation took camera");
        log("Drone: Lua rotate/look, pitch validation, smooth short arc, cumulative targets, no position or region change");
    }

    void observe(MinecraftServer server) {
        var terrain = ClientManager.getInstance().call("terrain", null);
        var cancel = submit("enter");
        var close = submit("exit");
        check("CANCELLED".equals(error(waitFor(cancel))), "enter survived cancellation");
        check(!flag(ok(waitFor(close)), "active") && !flag(status(player, key), "active"), "cancel left a request");
        var start = game(server, () -> server.getPlayerList().getPlayer(player).chunkPosition());
        // 模拟上次异常中断留下的同名请求，旧坐标不能成为下一次的起点。
        var old = ok(command(request(player, key, "FULL", true, true, true)
                .replace("112", "68").replace("-82", "-41")));
        var one = submit("enter");
        var two = submit("enter");
        var result = ok(waitFor(one));
        long id = number(result, "id");
        check(flag(result, "active") && number(ok(waitFor(two)), "id") == id && number(ok(run("enter")), "id") == id,
                "duplicate sessions");
        check(number(result, "chunkX") == start.x && number(result, "chunkZ") == start.z, "restored stale drone position");
        var claim = status(player, key);
        check(number(claim, "version") == number(old, "version") + 1 && size(claim, "chunks") == 9
                && size(claim, "ready") == 9 && size(claim, "sent") == 9, "wrong area");
        check(size(visible(terrain), "chunks") == 9, "wrong local area");
        check(game(mc, () -> mc.getCameraEntity() == mc.player && mc.screen == null), "changed camera or screen");
        log("Drone: cancellation, duplicate entry, reused source at player, nine synced chunks, unchanged camera");
        var lua = ClientManager.getInstance().call("lua_instance",
                new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("path", "drone-check/move.lua")));
        var ref = ok(waitFor(lua.get("read", null))).get("ref").orElseThrow().toJava(luaRef.class);
        turns(ref, result, number(claim, "version"));
        check("INVALID_ARGUMENT".equals(error(run("move 1 0 0 0"))), "accepted zero duration");
        check("INVALID_ARGUMENT".equals(error(run("move 1e20 0 0 1"))), "accepted out-of-world target");
        check(flag(script(ref, "lift"), "accepted"), "player Lua could not move drone");
        until("vertical arrival", () -> coord(ok(run("enter")), "y") == coord(result, "y") + 2);
        check(number(status(player, key), "version") == number(claim, "version"), "vertical move resubmitted area");
        check(flag(script(ref, "fly"), "accepted"), "horizontal movement");
        check(flag(script(ref, "pan"), "accepted"), "timed Lua rotate");
        until("turn while moving", () -> facing(ok(run("enter")), 290, 55));
        until("six chunk transitions", () -> coord(ok(run("enter")), "x") == coord(result, "x") + 96);
        var reached = ok(run("enter"));
        var moved = status(player, key);
        check(number(reached, "chunkX") == start.x + 6 && number(moved, "version") == number(claim, "version") + 6
                && size(moved, "ready") == 9 && size(moved, "sent") == 9, "crossing did not refresh one area per boundary");
        check(game(server, () -> server.getPlayerList().getPlayer(player).chunkPosition().equals(start)), "moved player");
        check(size(visible(terrain), "chunks") == 9, "movement retained old area");
        log("Drone: Lua move, no request for height-only change, six adjacent area updates, stationary player");
        ok(command(request(player, "independent", "FULL", false, true, false)));
        var exit1 = submit("exit");
        var exit2 = submit("exit");
        check(!flag(ok(waitFor(exit1)), "active") && !flag(ok(waitFor(exit2)), "active")
                && !flag(ok(run("exit")), "active"), "repeat exit");
        until("precise exit", () -> size(visible(terrain), "chunks") == 1 && !flag(status(player, key), "active"));
        check(flag(status(player, "independent"), "active"), "drone released unrelated request");
        check(release(player, "independent"), "release other source");
        until("clear after exit", () -> size(visible(terrain), "chunks") == 0);
        var resumed = script(ref, "enter");
        check(facing(ok(run("enter")), 290, 55), "lost orientation on re-entry");
        check(number(resumed, "id") != id && coord(resumed, "x") == coord(reached, "x")
                && coord(resumed, "y") == coord(reached, "y"), "lost local position on re-entry");
        check(game(mc, () -> ClientBackend.getInstance().release("drone")), "release idle module");
        until("module releases server claim", () -> !flag(status(player, key), "active")
                && size(visible(terrain), "chunks") == 0);
        check(coord(ok(run("enter")), "x") == coord(reached, "x"), "lost local position on module release");
        check(facing(ok(run("enter")), 290, 55), "lost orientation on module release");
        ok(run("look 320 85 60000"));
        long revision = number(status(player, key), "version");
        ok(run("move 320 0 0 5"));
        until("crossing submitted", () -> number(status(player, key), "version") > revision);
        check(!flag(script(ref, "exit"), "active"), "Lua exit");
        var interrupted = ok(run("enter"));
        check(coord(interrupted, "pitch") < 85, "restored unfinished rotation target");
        log("Drone: movement + rotation, orientation retained across release, no unfinished rotation restored");
        check(coord(interrupted, "x") < coord(reached, "x") + 320
                && size(status(player, key), "chunks") == 9, "restored unfinished destination");
        check(!flag(ok(run("exit")), "active"), "release interrupted session");
        waitFor(ref.destroy());
        log("Drone: idempotent exit, independent source retained, module release, cancelled in-flight destination");
    }

    void reopened(MinecraftServer server) {
        var start = game(server, () -> server.getPlayerList().getPlayer(player).chunkPosition());
        var entered = ok(run("enter"));
        check(facing(entered, 180, 65), "orientation leaked across world reopen");
        check(number(entered, "chunkX") == start.x && number(entered, "chunkZ") == start.z, "reopen restored old drone");
        ok(run("exit"));
        log("Drone: reopening the world resets the client position to the player");
    }

    void beforeReselect() {
        var entry = ok(run("enter"));
        ok(run("look 90 70"));
        ok(run("move 32 0 0 150"));
        until("move before changing accounts", () -> coord(ok(run("enter")), "x") == coord(entry, "x") + 32);
    }

    void reselected(MinecraftServer server) {
        until("old account inactive", () -> "NOT_ACTIVE".equals(error(run("move 0 0 0 10"))));
        var start = game(server, () -> server.getPlayerList().getPlayer(player).chunkPosition());
        until("new account can enter", () -> {
            var next = run("enter");
            if ("BUSY".equals(error(next))) return false;
            check(facing(ok(next), 180, 65), "same pack restored old orientation");
            check(number(ok(next), "chunkX") == start.x && number(next, "chunkZ") == start.z, "same pack restored old pose");
            return true;
        });
        check(!flag(ok(run("exit")), "active"), "new account exit");
        log("Drone: same-pack reselection revoked the running observation and previous player-table position");
    }
}

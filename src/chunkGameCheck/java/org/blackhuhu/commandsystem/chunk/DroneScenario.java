package org.blackhuhu.commandsystem.chunk;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.world.level.ChunkPos;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.luaRef;
import org.blackhuhu.commandsystem.backend.ClientBackend;
import org.blackhuhu.commandsystem.database.ClientManager;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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

    /** 供实景复核的独立入口。等待游戏刻而非阻塞客户端主线程。 */
    void landscape(MinecraftServer server) {
        var first = ok(run("enter"));
        DroneRenderCheck.view("initial terrain", 180, 25);
        log("Landscape: entered at " + coord(first, "x") + ", " + coord(first, "y") + ", " + coord(first, "z"));
        log(game(mc, () -> "Render distance=" + mc.options.getEffectiveRenderDistance() + " FOV=" + mc.options.fov().get()
                + " FPS limit=" + mc.options.framerateLimit().get()));
        ticks(server, 80);
        long version = number(region(server, first), "version");
        DroneRenderCheck.arrows(server, mc);
        ok(run("look 180 25"));
        DroneRenderCheck.view("restore after arrows", 180, 25);
        check(number(status(player, key), "version") == version, "arrows modified chunk request");
        DroneRenderCheck.heldFlight(server, mc);
        ok(run("look 180 65"));
        DroneRenderCheck.view("river approach", 180, 65);
        DroneRenderCheck.trace(true);
        travel(4.5, 121.62, 3.691, 300);
        travel(88.5, 121.62, 3.691, 4200);
        ticks(server, 40);
        DroneRenderCheck.record("River at rest");
        log(game(server, () -> {
            var pos = new net.minecraft.core.BlockPos(88, 62, -24);
            var world = server.overworld();
            return "River surface " + world.getBlockState(pos) + " floor Y=" + world.getHeight(
                    net.minecraft.world.level.levelgen.Heightmap.Types.OCEAN_FLOOR, pos.getX(), pos.getZ());
        }));
        ticks(server, 60);
        DroneRenderCheck.record("River after waiting");
        var playerChunk = game(server, () -> server.getPlayerList().getPlayer(player).chunkPosition());
        var edge = game(server, () -> server.getPlayerList().getViewDistance()) + 2;
        double border = 16 * (playerChunk.x + edge) + 8.5;
        travel(border, 121.62, 3.691, 1100);
        ticks(server, 35);
        DroneRenderCheck.seam(server, player);
        DroneRenderCheck.record("At seam, outbound");
        ticks(server, 220);
        double remoteX = Math.max(228.5, border + 64);
        travel(remoteX, 121.62, 3.691, 4800);
        DroneRenderCheck.view("remote landscape", 180, 65);
        check(game(mc, () -> mc.level.getChunkSource().getChunkNow((int) remoteX >> 4, 0) == null),
                "landscape not outside player cache");
        region(server, ok(run("enter")));
        DroneRenderCheck.record("Landscape outside vanilla range");
        DroneRenderCheck.trace(false);
        ok(run("move 64 0 0 3600"));
        DroneRenderCheck.streamingTurn(server, mc);
        until("movement with rotation", () -> Math.abs(coord(ok(run("enter")), "x") - remoteX - 64) < 0.01);
        region(server, ok(run("enter")));
        DroneRenderCheck.trace(true);
        ok(run("look 135 40 600"));
        DroneRenderCheck.view("diagonal landscape", 135, 40);
        DroneRenderCheck.record("Landscape diagonal");
        ticks(server, 70);
        ok(run("look 180 65 300"));
        travel(border, 121.62, 3.691, 4800);
        ticks(server, 30);
        DroneRenderCheck.seam(server, player);
        DroneRenderCheck.record("At seam, inbound");
        travel(88.5, 121.62, 3.691, 4800);
        ticks(server, 60);
        DroneRenderCheck.record("Return to river");
        ok(run("look 180 90 400"));
        DroneRenderCheck.view("top down landscape", 180, 90);
        DroneRenderCheck.record("River overhead");
        ticks(server, 60);
        DroneRenderCheck.trace(false);
        ok(run("exit"));
    }

    private void travel(double x, double y, double z, int duration) {
        var from = ok(run("enter"));
        ok(run("move " + (x - coord(from, "x")) + " " + (y - coord(from, "y")) + " " + (z - coord(from, "z"))
                + " " + duration));
        until("landscape flight", () -> {
            var state = ok(run("enter"));
            return Math.abs(coord(state, "x") - x) + Math.abs(coord(state, "y") - y)
                    + Math.abs(coord(state, "z") - z) < 0.01;
        });
    }

    private static void ticks(MinecraftServer server, int ticks) {
        long tick = game(server, server::getTickCount);
        until("terrain frame wait", () -> game(server, server::getTickCount) - tick >= ticks);
    }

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

    private static boolean atLaunch(DataObject state, int bodyZ) {
        long back = number(state, "chunkZ") - bodyZ;
        return back == 3 || back == 4; // 后移 24 / tan(25°) 格
    }

    private void turns(luaRef ref, DataObject initial, long areaVersion) {
        check(facing(initial, 180, 25), "initial orientation");
        check(flag(script(ref, "turn"), "accepted") && facing(ok(run("enter")), 195.5, 20), "relative Lua turn");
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
        DroneRenderCheck.view("rotated frame", 45, 80);
        log("Drone: Lua rotate/look, pitch validation, smooth short arc, cumulative targets, same position and unchanged request");
    }

    void observe(MinecraftServer server) {
        var terrain = ClientManager.getInstance().call("terrain", null);
        DroneRenderCheck.toggle(player, key);
        // 相机先恢复，移除票据后关闭回执可能仍在路上。等待同一次退出结束再测准备中取消。
        check(!flag(ok(run("exit")), "active"), "V close acknowledgement");
        var cancel = submit("enter");
        var close = submit("exit");
        String cancelled = error(waitFor(cancel));
        check("CANCELLED".equals(cancelled), "enter survived cancellation " + cancelled);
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
        check(number(result, "chunkX") == start.x && atLaunch(result, start.z), "restored stale drone position");
        var claim = region(server, result);
        check(number(claim, "version") == number(old, "version") + 1 && size(claim, "chunks") > 0,
                "wrong initial area");
        check(size(visible(terrain), "chunks") == size(claim, "chunks"), "wrong local area");
        DroneRenderCheck.view("entered drone", 180, 25);
        log("Drone: cancellation, duplicate entry, reused source at player, native perspective and supplemental terrain");
        var lua = ClientManager.getInstance().call("lua_instance",
                new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("path", "drone-check/move.lua")));
        var ref = ok(waitFor(lua.get("read", null))).get("ref").orElseThrow().toJava(luaRef.class);
        turns(ref, result, number(claim, "version"));
        overlap(server, result);
        check("INVALID_ARGUMENT".equals(error(run("move 1 0 0 0"))), "accepted zero duration");
        check("INVALID_ARGUMENT".equals(error(run("move 1e20 0 0 1"))), "accepted out-of-world target");
        check(flag(script(ref, "lift"), "accepted"), "player Lua could not move drone");
        until("vertical arrival", () -> coord(ok(run("enter")), "y") == coord(result, "y") + 2);
        long beforeFlight = number(status(player, key), "version");
        check(flag(script(ref, "fly"), "accepted"), "horizontal movement");
        check(flag(script(ref, "pan"), "accepted"), "timed Lua rotate");
        until("turn while moving", () -> facing(ok(run("enter")), 290, 55));
        until("ten chunk transitions", () -> coord(ok(run("enter")), "x") == coord(result, "x") + 160);
        var reached = ok(run("enter"));
        var moved = region(server, reached);
        check(number(reached, "chunkX") == start.x + 10 && number(moved, "version") > beforeFlight,
                "crossing missed a region");
        var destination = new ChunkPos((int) number(reached, "chunkX"), (int) number(reached, "chunkZ"));
        until("background arrival", () -> DroneRenderCheck.loaded(terrain, destination));
        check(game(server, () -> server.getPlayerList().getPlayer(player).chunkPosition().equals(start)), "moved player");
        until("movement retained old area", () -> coords(visible(terrain)).equals(coords(moved)));
        log("Drone: Lua move, ten adjacent steps, stationary player");
        ok(run("look 180 90"));
        DroneRenderCheck.far(server, reached);
        ok(run("look 290 55"));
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
                && size(status(player, key), "chunks") >= 25, "restored unfinished destination");
        check(!flag(ok(run("exit")), "active"), "release interrupted session");
        waitFor(ref.destroy());
        log("Drone: idempotent exit, independent source retained, module release, cancelled in-flight destination");
    }

    void reopened(MinecraftServer server) {
        var start = game(server, () -> server.getPlayerList().getPlayer(player).chunkPosition());
        var entered = ok(run("enter"));
        check(facing(entered, 180, 25), "orientation leaked across world reopen");
        check(number(entered, "chunkX") == start.x && atLaunch(entered, start.z), "reopen restored old drone");
        DroneRenderCheck.controls(server, player, key);
        check(!flag(ok(run("exit")), "active"), "Esc close acknowledgement");
        highView(server);
        ok(run("exit"));
        log("Drone: reopening the world resets the client position to the player");
    }

    private void highView(MinecraftServer server) {
        var from = ok(run("enter"));
        int old = game(mc, () -> mc.options.renderDistance().get());
        var shortRange = region(server, from);
        setDistance(server, 6);
        var wide = region(server, from);
        check(size(wide, "chunks") > size(shortRange, "chunks"), "player render distance ignored");
        long stamp = number(wide, "version");
        ok(run("look 180 25"));
        ok(run("move 0 32 0 850"));
        DroneRenderCheck.atHeight(coord(from, "y") + 32);
        DroneRenderCheck.arrows(server, mc);
        ok(run("look 358 89"));
        DroneRenderCheck.view("before pitch limit", 358, 89);
        DroneRenderCheck.limit(mc);
        ok(run("look 180 65"));
        DroneRenderCheck.view("after sustained rotation", 180, 65);
        check(number(status(player, key), "version") == stamp, "turn or height changed radius");
        DroneRenderCheck.highFlight(server, mc);
        ok(run("move 0 -32 0 750"));
        DroneRenderCheck.atHeight(coord(from, "y"));
        setDistance(server, old);
        region(server, ok(run("enter")));
        log("Radius followed client 3 -> 6 -> 3, camera rotation and elevation did not resubmit");
    }

    private void setDistance(MinecraftServer server, int distance) {
        game(mc, () -> {
            mc.options.renderDistance().set(distance);
            mc.options.broadcastOptions();
            return true;
        });
        until("new tracking distance " + distance, () -> game(server, () ->
                server.getPlayerList().getPlayer(player).getChunkTrackingView() instanceof ChunkTrackingView.Positioned body
                        && body.viewDistance() == distance));
    }

    private static Set<ChunkPos> coords(DataObject data) {
        var positions = new HashSet<ChunkPos>();
        for (var item : data.get("chunks").orElseThrow().toJava(List.class)) {
            var point = ((ValueContainer) item).toJava(DataObject.class);
            check(positions.add(new ChunkPos((int) number(point, "x"), (int) number(point, "z"))), "duplicate cell");
        }
        return positions;
    }

    /** 独立枚举原版跟踪范围，通过已注册系统指令比较实际请求的每个坐标。 */
    private DataObject region(MinecraftServer server, DataObject state) {
        var center = new ChunkPos((int) number(state, "chunkX"), (int) number(state, "chunkZ"));
        var expected = game(server, () -> {
            var body = (ChunkTrackingView.Positioned) server.getPlayerList().getPlayer(player).getChunkTrackingView();
            var wanted = new HashSet<ChunkPos>();
            ChunkTrackingView.of(center, body.viewDistance()).forEach(pos -> {
                if (!body.contains(pos)) wanted.add(pos);
            });
            return wanted;
        });
        until("exact supplemental region at " + center, () -> {
            var current = status(player, key);
            return flag(current, "active") && expected.equals(coords(current));
        });
        return status(player, key);
    }

    private void overlap(MinecraftServer server, DataObject launch) {
        var terrain = ClientManager.getInstance().call("terrain", null);
        var body = game(server, () -> server.getPlayerList().getPlayer(player).position());
        var center = new ChunkPos(BlockPos.containing(body));
        double y = coord(launch, "y");
        ok(run("look 180 90"));
        travel(center.getMiddleBlockX() + 0.5, y, center.getMiddleBlockZ() + 0.5, 350);
        var state = ok(run("enter"));
        var empty = region(server, state);
        check(flag(empty, "active") && key.equals(text(empty, "key")) && size(empty, "chunks") == 0
                && size(empty, "ready") == 0 && size(empty, "sent") == 0, "empty source removed or leaked data");
        until("no extra visibility", () -> size(visible(terrain), "chunks") == 0);
        check(!DroneRenderCheck.loaded(terrain, center), "native camera granted account read");
        DroneRenderCheck.nativeTerrain(server, center.getMiddleBlockPosition((int) Math.floor(y) - 12));

        // 只移动本体，观察中心始终留在原地。再次重叠必须保留相同来源和递增版本。
        game(server, () -> {
            server.getPlayerList().getPlayer(player).teleportTo(body.x + 32, body.y, body.z);
            return true;
        });
        until("player moved", () -> game(server, () -> server.getPlayerList().getPlayer(player).getChunkTrackingView()
                instanceof ChunkTrackingView.Positioned tracking && tracking.center().x == center.x + 2));
        var partial = region(server, state);
        check(size(partial, "chunks") > 0 && number(partial, "version") > number(empty, "version"), "no body handoff");
        game(server, () -> {
            server.getPlayerList().getPlayer(player).teleportTo(body.x, body.y, body.z);
            return true;
        });
        until("player returned", () -> game(server, () -> server.getPlayerList().getPlayer(player).getChunkTrackingView()
                instanceof ChunkTrackingView.Positioned tracking && tracking.center().equals(center)));
        var again = region(server, state);
        check(size(again, "chunks") == 0 && number(again, "version") > number(partial, "version"), "lost empty source");

        travel(coord(launch, "x"), y, coord(launch, "z"), 350);
        var away = region(server, launch);
        check(number(away, "version") > number(again, "version") && size(away, "chunks") > 0
                && number(ok(run("enter")), "id") == number(launch, "id"), "replaced source on leaving overlap");
        ok(run("look 45 80"));
        log("Overlap: same active source, actual extra cells 0 -> " + size(partial, "chunks") + " -> 0 -> "
                + size(away, "chunks") + ", no native duplication");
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
            check(facing(ok(next), 180, 25), "same pack restored old orientation");
            check(number(ok(next), "chunkX") == start.x && atLaunch(next, start.z), "same pack restored old pose");
            return true;
        });
        check(!flag(ok(run("exit")), "active"), "new account exit");
        log("Drone: same-pack reselection revoked the running observation and previous player-table position");
    }
}

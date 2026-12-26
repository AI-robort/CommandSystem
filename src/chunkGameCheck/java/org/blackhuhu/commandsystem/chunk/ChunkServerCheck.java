package org.blackhuhu.commandsystem.chunk;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.blackhuhu.commandsystem.api.database.annotation.RegisterDataHandle.Caller;
import org.blackhuhu.commandsystem.api.database.annotation.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.util.Side;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.blackhuhu.commandsystem.chunk.ChunkChecks.*;

@GameTestHolder
@PrefixGameTestTemplate(false)
public final class ChunkServerCheck {
    @Version("1")
    @RegisterDataHandle(value = "test:system_terrain", side = Side.SERVER, caller = Caller.SYSTEM)
    public static final class Restricted {
        private static DataHandle getHandle(DataTable ignored, DataObject data) {
            return ServerAccountManager.getInstance().call(SYSTEM, "terrain", null);
        }
    }

    // GameTestServer 加速推进游戏刻，区块生成和异步数据库任务仍按真实时间执行。
    @GameTest(template = "village/plains/houses/plains_small_house_1", timeoutTicks = 120000)
    public static void chunks(GameTestHelper test) {
        var work = CompletableFuture.runAsync(() -> run(test), Thread::startVirtualThread);
        work.whenComplete((ignored, failure) -> {
            if (failure != null) log("FAIL " + failure);
        });
        test.succeedWhen(() -> {
            test.assertTrue(work.isDone(), "等待区块测试");
            work.join();
        });
    }

    private static void run(GameTestHelper test) {
        var level = test.getLevel();
        var server = level.getServer();
        var manager = ServerAccountManager.getInstance();
        var a = UUID.randomUUID();
        var b = UUID.randomUUID();
        log("START server");
        check(player(a, "chunk_request").getBridges().isEmpty(), "player managed chunks");
        check(manager.call(SYSTEM, "chunk_request", null).getBridges().isEmpty(), "direct system bypass");
        check(player(a, "test:system_terrain").getBridges().isEmpty(), "automatic system-only handle");
        ok(waitFor(manager.call(SYSTEM, "test:system_terrain", null).get("visible", null)));
        check(read(player(a, "terrain")).values().isEmpty(), "guest visibility");
        check("NO_ACCOUNT".equals(error(command(request(a, "ghost", "FULL", true, true, false)))), "created account");
        manager.registerHandle("test:restricted", Caller.SYSTEM, (table, key, data) -> manager.call(SYSTEM, "terrain", null));
        check(player(a, "test:restricted").getBridges().isEmpty(), "manual SYSTEM");
        ok(waitFor(manager.call(SYSTEM, "test:restricted", null).get("visible", null)));
        manager.registerHandle("test:player", Caller.PLAYER, (table, key, data) -> player(a, "terrain"));
        check(manager.call(SYSTEM, "test:player", null).getBridges().isEmpty(), "manual PLAYER");
        check(read(player(a, "test:player")).values().isEmpty(), "manual player read");
        log("Guest, command-only grant, annotated SYSTEM and manual SYSTEM/PLAYER permissions");
        select(player(a, "control_pack"));
        select(player(b, "control_pack"));
        var first = player(a, "terrain");
        var second = player(b, "terrain");
        check(size(visible(first), "chunks") == 0 && size(visible(second), "chunks") == 0, "initial view");
        ok(command(request(a, "observer", "FULL", false, true, false)));
        check(dirty(first, "visible") && !dirty(second, "visible"), "cross-account dirty");
        check(size(visible(first), "chunks") == 1 && !flag(ok(read(first)), "loaded"), "passive loaded");
        check(read(second).values().isEmpty(), "leaked coordinate");
        String order = request(b, "unit", "FULL", true, true, false);
        var created = ok(command(order));
        check(number(created, "version") == number(ok(command(order)), "version"), "duplicate changed version");
        check("INVALID_ARGUMENT".equals(error(command(order.replace("112", "2147483647")))), "oversized coordinate");
        check("INVALID_ARGUMENT".equals(error(command(order.replace("FULL", "INVALID")))), "bad level");
        check("NO_RECIPIENT".equals(error(command(request(null, "bad", "FULL", false, false, true)))), "missing recipient");
        check("INVALID_ARGUMENT".equals(error(command(order.replace("112", "1.5")))), "truncated fractional position");
        until("FULL", () -> size(status(b, "unit"), "ready") == 1);
        check(dirty(first, "read"), "passive reader not invalidated");
        var firstBlock = ok(read(first));
        check(number(firstBlock, "revision") == number(ok(read(second)), "revision"), "different public revisions");
        check(size(status(b, "unit"), "chunks") == 1, "duplicate position");
        log("Real FULL ticket, no-load query, shared chunk, isolated visibility, dirty and validation");
        ok(command(request(b, "unit", "BLOCK_TICKING", true, true, false)));
        until("BLOCK_TICKING", () -> game(server, () -> level.getChunkSource().isPositionTicking(
                net.minecraft.world.level.ChunkPos.asLong(112, -82))));
        ok(command(request(null, "enemy", "ENTITY_TICKING", true, false, false)));
        var position = new net.minecraft.core.BlockPos(112 * 16 + 7, 100, -82 * 16 + 7);
        until("ENTITY_TICKING", () -> game(server, () -> level.isPositionEntityTicking(position)));
        check(size(status(null, "enemy"), "sent") == 0, "AI sent chunks");
        check(size(ok(command("chunk visible {}")), "chunks") == 0, "AI gained vision");
        check(release(b, "unit") && !release(b, "unit"), "release idempotence");
        check(read(second).values().isEmpty() && flag(read(first), "loaded"), "release leaked vision or removed other force");
        var entity = game(server, () -> {
            var stand = new ArmorStand(level, position.getX(), position.getY(), position.getZ());
            stand.setNoGravity(true);
            check(level.addFreshEntity(stand), "entity not added");
            return stand;
        });
        until("entity survived idle timeout", () -> game(server, () -> entity.tickCount > 320));
        game(server, () -> { entity.discard(); return true; });
        log("BLOCK_TICKING, ENTITY_TICKING and 320+ entity ticks without players");
        ok(command(request(b, "observer", "FULL", true, true, false)));
        check(release(null, "enemy"), "AI release");
        until("demote", () -> "FULL".equals(text(ok(read(first)), "level")));
        check(release(b, "observer"), "last forced release");
        until("passive does not pin", () -> !flag(ok(read(first)), "loaded"));
        check(release(a, "observer"), "observer release");
        var anonymous = ok(command(request(null, "key", "FULL", false, true, false).replace("\"key\":\"key\",", "")));
        check(release(null, text(anonymous, "key")), "generated key release");
        log("Downgrade, passive unload, individual owner release and generated source");
        String cells = java.util.stream.IntStream.range(0, 25)
                .mapToObj(i -> "{\"x\":" + (162 + i % 5) + ",\"z\":" + (98 + i / 5) + "}")
                .collect(java.util.stream.Collectors.joining(","));
        var batch = request(null, "batch", "FULL", true, true, false).replace(CELL + "," + CELL, cells);
        ok(command(batch));
        until("25 cells in batches", () -> size(status(null, "batch"), "ready") == 25);
        log("Ready: 25/25");
        check(size(ok(command("chunk visible {}")), "chunks") == 25, "batched visibility");
        ok(command(batch.replace(cells, CELL)));
        until("replaced", () -> size(status(null, "batch"), "ready") == 1
                && game(server, () -> level.getChunkSource().getChunkNow(162, 98) == null));
        log("Replaced 25 cells with 1 and unloaded old region");
        check(release(null, "batch"), "batch release");
        ok(command(batch));
        check(release(null, "batch"), "pending release");
        long tick = game(server, server::getTickCount);
        until("pending drain", () -> game(server, server::getTickCount) > tick + 40);
        check(!flag(status(null, "batch"), "active") && game(server,
                () -> level.getChunkSource().getChunkNow(166, 102) == null), "late force revived");
        log("25 requested chunks, replacement, release during loading");
        log("PASS");
    }
}

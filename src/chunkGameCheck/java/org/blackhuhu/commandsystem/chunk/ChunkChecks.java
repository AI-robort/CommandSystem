package org.blackhuhu.commandsystem.chunk;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.backend.ServerBackend;
import org.blackhuhu.commandsystem.database.ServerAccountManager;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.concurrent.CompletableFuture;

final class ChunkChecks {
    static final String PACK = "commandsystem:starter#1739b289-85c6-45b7-9c67-b2b047924cf6";
    static final CallIdentity.SystemIdentity SYSTEM = new CallIdentity.SystemIdentity() {};
    static final String CELL = "{\"x\":112,\"z\":-82}";
    static final String DIM = "minecraft:overworld";
    static final Path REPORT = Path.of(System.getProperty("commandsystem.chunkCheck"));

    static void check(boolean good, String label) {
        if (!good) throw new AssertionError(label);
    }

    static void log(String message) {
        try { Files.writeString(REPORT, message + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND); }
        catch (IOException failure) { throw new UncheckedIOException(failure); }
    }

    static <T> T waitFor(CompletionStage<T> step) {
        return step.toCompletableFuture().orTimeout(20, TimeUnit.SECONDS).join();
    }

    static <T> T game(Executor executor, Supplier<T> action) {
        return waitFor(CompletableFuture.supplyAsync(action, executor));
    }

    static void until(String label, BooleanSupplier verified) {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
        while (!verified.getAsBoolean()) {
            if (System.nanoTime() >= end) throw new AssertionError("timeout " + label);
            try { Thread.sleep(45); }
            catch (InterruptedException stop) { throw new AssertionError(stop); }
        }
    }

    static String text(DataObject data, String key) { return data.get(key).orElseThrow().toJava(String.class); }
    static boolean flag(DataObject data, String key) {
        return data.get(key).map(f -> f.toJava(Boolean.class)).orElse(false);
    }
    static long number(DataObject data, String key) { return data.get(key).orElseThrow().toJava(Long.class); }
    static int size(DataObject data, String key) { return data.get(key).orElseThrow().toJava(List.class).size(); }
    static String error(DataObject data) { return data.get("errorCode").map(f -> f.toJava(String.class)).orElse(""); }
    static DataObject ok(DataObject data) {
        check(error(data).isEmpty(), "unexpected failure " + error(data));
        return data;
    }

    static String target(UUID player, String key) {
        return (player == null ? "" : "\"player\":\"" + player + "\",") + "\"key\":\"" + key + "\"";
    }

    static String request(UUID player, String key, String level, boolean force, boolean visible, boolean sync) {
        return "chunk request {" + target(player, key) + ",\"dimension\":\"" + DIM + "\",\"chunks\":[" + CELL
                + "," + CELL + "],\"force\":" + force + ",\"level\":\"" + level + "\",\"visible\":" + visible
                + ",\"sync\":" + sync + "}";
    }

    static DataObject command(String line) {
        return waitFor(ServerBackend.getInstance().function(SYSTEM, line));
    }

    static DataObject status(UUID player, String key) {
        return ok(command("chunk status {" + target(player, key) + "}"));
    }

    static boolean release(UUID player, String key) {
        return flag(ok(command("chunk release {" + target(player, key) + "}")), "released");
    }

    static DataHandle player(UUID id, String name) {
        return ServerAccountManager.getInstance().call((CallIdentity.PlayerIdentity) () -> id, name, null);
    }

    static void select(DataHandle selector) {
        var data = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("key", PACK));
        check(PACK.equals(text(ok(waitFor(selector.get("select", data))), "controlPackKey")), "select");
    }

    static DataObject read(DataHandle terrain) {
        var data = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("dimension", DIM, "x", 112L, "z", -82L));
        return waitFor(terrain.get("read", data));
    }

    static DataObject visible(DataHandle terrain) { return ok(waitFor(terrain.get("visible", null))); }
    static boolean dirty(DataHandle handle, String bridge) {
        return handle.getBridges().get(bridge).getDirtyMark().getAsBoolean();
    }
}

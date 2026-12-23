package org.blackhuhu.commandsystem.database;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** 两个游戏入口共用的玩家操作。磁盘仅用于模拟外部编辑，内容、版本和脏状态都经已签发的句柄观察。 */
final class WatchedModelScenario {
    private static final Path SOURCE = Path.of("bake-input.txt");
    private static final Path PRODUCT = Path.of("config/command_system/cache/watched/model.txt");
    private static final long SETTLE = TimeUnit.MILLISECONDS.toNanos(850);

    private final Supplier<DataHandle> request;
    private DataHandle handle;
    private CompletableFuture<DataObject> pending;
    private int phase;
    private long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
    private long nextRead;
    private boolean notified;
    private String last = "";

    WatchedModelScenario(Supplier<DataHandle> request) {
        this.request = request;
        apply();
    }

    private void apply() {
        handle = request.get();
        if (!"200".equals(handle.key().orElseThrow()) || !handle.getBridges().keySet().equals(Set.of("read")))
            throw new AssertionError("模型句柄未按协议签发");
    }

    private boolean dirty() { return handle.getBridges().get("read").getDirtyMark().getAsBoolean(); }

    boolean tick() throws IOException {
        long now = System.nanoTime();
        if (now > deadline) throw new AssertionError("模型句柄超时，阶段 " + phase + " 内容 " + last);
        if (now < nextRead) return false;
        if (pending == null) {
            if (phase >= 1 && phase <= 4 && !notified) {
                if (!dirty()) return false;
                notified = true;
            }
            if (phase == 5 && dirty()) throw new AssertionError("自写或只改时间戳导致了再次置脏");
            pending = handle.get("read", null).toCompletableFuture();
            return false;
        }
        if (!pending.isDone()) return false;
        DataObject answer = pending.join();
        pending = null;
        nextRead = now + TimeUnit.MILLISECONDS.toNanos(40);
        String error = answer.get("errorCode").map(value -> value.toJava(String.class)).orElse("");
        if ("REAPPLY".equals(error) && phase > 0 && phase < 5) {
            apply();
            return false;
        }
        if (!error.isEmpty()) throw new AssertionError("模型读取失败 " + error);
        last = answer.get("content").orElseThrow().toJava(String.class);
        long checks = answer.get("checks").orElseThrow().toJava(Long.class);
        long writes = answer.get("writes").orElseThrow().toJava(Long.class);
        if (checks == 0 || dirty()) return false;
        if (writes > phase || checks > phase + 1L) throw new AssertionError("成品重复烘焙 " + checks + "/" + writes);
        if (phase == 5) {
            if (writes != 4 || checks != 5 || !last.equals("second-4"))
                throw new AssertionError("自写后检查次数、写入次数或内容错误 " + checks + "/" + writes + " " + last);
            return true;
        }
        String expected = switch (phase) {
            case 0 -> "";
            case 1 -> "first-1";
            default -> "second-" + phase;
        };
        if (!last.equals(expected) || writes != phase) return false;
        switch (phase) {
            case 0 -> Files.writeString(SOURCE, "first");
            case 1 -> Files.writeString(SOURCE, "second");
            case 2 -> Files.writeString(PRODUCT, "external edit");
            case 3 -> Files.delete(PRODUCT);
            case 4 -> {
                Files.setLastModifiedTime(PRODUCT, FileTime.fromMillis(System.currentTimeMillis() + 5000));
                nextRead = now + SETTLE;
            }
            default -> throw new AssertionError(phase);
        }
        phase++;
        notified = false;
        deadline = now + TimeUnit.SECONDS.toNanos(20);
        return false;
    }
}

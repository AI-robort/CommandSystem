package org.blackhuhu.commandsystem.database;

import org.blackhuhu.commandsystem.api.database.annotation.RegisterDataBridge;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.file.FileWebParser;
import org.blackhuhu.commandsystem.api.database.file.RegisterFileCodec;
import org.blackhuhu.commandsystem.api.subsystem.file_web.RegisterFileWebParser;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.file_reader_write.TextFileReader;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** 只有真实登记的文件解析结果带解析次数，玩家检查器不访问计数器或存储实例。 */
@Version("2.0")
@RegisterFileCodec("webprobe")
@RegisterFileWebParser("WebProbe")
public final class FileWebProbe extends TextFileReader implements FileWebParser {
    private final AtomicInteger reads = new AtomicInteger();
    private final CompletableFuture<DataObject> entered = new CompletableFuture<>();
    private final CompletableFuture<Void> resume = new CompletableFuture<>();

    @Override public DataObject readResource(byte[] bytes) throws IOException {
        var data = super.readResource(bytes);
        data.put("memory", true);
        return data;
    }

    @Override public List<Import> parse(DataObject file) {
        if ("wait".equals(file.get("content").orElseThrow().toJava(String.class))) {
            entered.complete(new org.blackhuhu.commandsystem.util.data_object.DataObject());
            resume.orTimeout(10, TimeUnit.SECONDS).join();
            return List.of(new Import("late.lua", "late"));
        }
        file.put("parses", (long) reads.incrementAndGet());
        return List.of();
    }

    @RegisterDataBridge
    private CompletionStage<DataObject> entered(DataTable table, DataObject unused) { return entered; }

    @RegisterDataBridge
    private CompletionStage<DataObject> resume(DataTable table, DataObject unused) {
        resume.complete(null);
        return entered;
    }

    @Version("1.0") @RegisterDataHandle(value = "test:web-gate", side = Side.SERVER, localOnly = true)
    public static final class Gate {
        public static DataHandle getHandle(DataTable table, DataObject input) {
            var gate = table.bridges(ROOT, DataStorage.class).child("webprobe", FileWebProbe.class);
            return table.handle(Map.of("entered", gate.wrap("entered", () -> true), "resume", gate.wrap("resume", () -> true)));
        }
    }

    @Version("1.0") @RegisterFileWebParser("webprobe")
    public static final class Older implements FileWebParser {
        @Override public List<Import> parse(DataObject file) { throw new AssertionError("使用了落选的解析器"); }
    }

    @Version("1.0") @RegisterFileCodec("diskonly") @RegisterFileWebParser("diskonly")
    public static final class DiskOnly implements DataFileReader.Reader, FileWebParser {
        @Override public DataObject read(Path file) { throw new AssertionError("资源被写入临时文件 " + file); }
        @Override public List<Import> parse(DataObject file) { return List.of(); }
    }
}

package org.blackhuhu.commandsystem.database;

import net.neoforged.fml.loading.FMLPaths;
import org.blackhuhu.commandsystem.api.database.annotation.RegisterDataBridge;
import org.blackhuhu.commandsystem.api.database.cache.BakeFunction;
import org.blackhuhu.commandsystem.api.database.cache.BakePort;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.storage.StorageChanges;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDatabase;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.file.build;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** 隔离游戏中的文件业务。句柄只允许读取固定资源，客户端不能指定磁盘路径或要求重烘焙。 */
@Version("1") @RegisterDatabase("watched_bake")
public final class WatchedModel implements DataStorage, BakeFunction {
    private final Path source = Path.of("bake-input.txt").toAbsolutePath();
    private final Path product = build.BAKE.resolve(FMLPaths.CONFIGDIR.get()).resolve("watched/model.txt");
    private StorageChanges changes;
    private long generated;
    private volatile long checks, writes;

    @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
    @Override public void init(DataObject shared) {
        changes = shared.get(CHANGES).orElseThrow().toJava(StorageChanges.class);
    }

    @Override public void bake(BakePort port) {
        if (Side.current() != Side.SERVER) return;
        checks++;
        changes.watchBake(port, source, product, queue -> {
            if (Side.current() != Side.SERVER) throw new AssertionError("烘焙端错误");
            try {
                long revision = ++generated;
                Files.writeString(product, Files.readString(source) + "-" + revision);
                // 框架在生成函数返回后才发布成品并通知读取桥。按队列顺序交付计数，避免把发布通知误判为下一轮修改。
                queue.submit(ignored -> writes = revision);
            } catch (IOException error) {
                throw new UncheckedIOException(error);
            }
        });
    }

    @RegisterDataBridge("model")
    private CompletionStage<DataObject> model(DataTable table, DataObject input) {
        return CompletableFuture.supplyAsync(() -> new org.blackhuhu.commandsystem.util.data_object.DataObject(
                Map.of("content", read(product), "checks", checks, "writes", writes)));
    }

    @RegisterDataBridge("note")
    private CompletionStage<DataObject> note(DataTable table, DataObject input) {
        return CompletableFuture.supplyAsync(() -> new org.blackhuhu.commandsystem.util.data_object.DataObject(
                Map.of("content", read(Path.of("watch-source.txt")))));
    }

    private static String read(Path file) {
        try { return Files.readString(file); }
        catch (NoSuchFileException missing) { return ""; }
        catch (IOException error) { throw new UncheckedIOException(error); }
    }

    @Version("1") @RegisterDataHandle("test:watched-model")
    public static final class ModelHandle {
        public static DataHandle getHandle(DataTable table, DataObject request) {
            var files = table.bridges("watched_bake", WatchedModel.class);
            return table.handle(Map.of("read", files.wrap("model", () -> true, input -> input == null)));
        }
    }

    @Version("1") @RegisterDataHandle(value = "test:local-note", side = Side.CLIENT, localOnly = true)
    public static final class NoteHandle {
        public static DataHandle getHandle(DataTable table, DataObject request) {
            var note = table.bridges("watched_bake", WatchedModel.class).source(Path.of("watch-source.txt"));
            return table.handle(Map.of("read", note.wrap("note", () -> true, input -> input == null)));
        }
    }
}

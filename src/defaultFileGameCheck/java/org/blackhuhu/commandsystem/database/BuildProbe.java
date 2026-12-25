package org.blackhuhu.commandsystem.database;

import net.neoforged.fml.loading.FMLPaths;
import org.blackhuhu.commandsystem.api.database.annotation.Bake;
import org.blackhuhu.commandsystem.api.database.annotation.RegisterDataBridge;
import org.blackhuhu.commandsystem.api.database.cache.BakeFunction;
import org.blackhuhu.commandsystem.api.database.cache.BakePort;
import org.blackhuhu.commandsystem.api.database.file.BuildReader;
import org.blackhuhu.commandsystem.api.database.file.RegisterFileCodec;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.storage.StorageChanges;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.subsystem.file_save.Config;
import org.blackhuhu.commandsystem.api.subsystem.file_save.ConfigWriter;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDatabase;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.file.DefaultBuild;
import org.blackhuhu.commandsystem.database.file.build;
import org.blackhuhu.commandsystem.subsystem.file_reader_write.TextFileReader;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** 隔离游戏中真实登记的配置和烘焙使用者。玩家只能观察已完成的结果，不能指定系统要读取的引用。 */
@Version("1") @RegisterDatabase(BuildProbe.KEY)
public final class BuildProbe implements DataStorage, Config, BakeFunction {
    /** 只登记普通文件读取器，故意没有同后缀的文件网解析器。 */
    @Version("1.0") @RegisterFileCodec("plainfile")
    public static final class PlainFile extends TextFileReader {}

    static final String KEY = "test:build-result";
    private BuildReader builds;
    private DataObject configured;
    private volatile DataObject result;
    private int rounds;

    /** Lua 指令测试单独计数，不能重复执行用于验证资源重载的清单读取。 */
    @Version("1") @RegisterDatabase("test:command-probe")
    public static final class CommandProbe implements DataStorage, BakeFunction {
        private volatile long writes;
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
        @Override public void bake(BakePort port) { port.submit(ignored -> writes++); }

        @RegisterDataBridge
        private CompletionStage<DataObject> count(DataTable table, DataObject ignored) {
            return CompletableFuture.completedStage(new org.blackhuhu.commandsystem.util.data_object.DataObject(
                    Map.of("commandWrites", writes)));
        }
    }

    @Version("1") @RegisterDataHandle(value = "test:command-probe", localOnly = true)
    public static final class CommandOutput {
        public static DataHandle getHandle(DataTable table, DataObject request) {
            var command = table.bridges("test:command-probe", CommandProbe.class);
            return table.handle(Map.of("read", command.wrap("count", () -> true, data -> data == null)));
        }
    }

    @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }

    @Override public void init(DataObject shared) {
        builds = shared.get(BUILD_READER).orElseThrow().toJava(BuildReader.class);
    }

    @Override public void create(ConfigWriter writer) {
        var forbidden = writer.side() == Side.CLIENT ? "only_server" : "selector";
        configured = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of(
                "config", writer.get("starter"),
                "selector", writer.get("selector"),
                "missing", writer.get(forbidden),
                "scanned", writer.manifests("defaults").get(DefaultBuild.RESOURCE)));
    }

    @Override public void bake(BakePort port) {
        var section = builds.manifest();
        var reference = section.get("starter").orElseThrow().toJava(String.class);
        // 修改返回的副本不能改变下一次检查和后续签发。
        section.put("starter", "changed");
        var answer = configured.copy();
        answer.put("build", builds.manifest());
        answer.put("baked", read(reference));
        answer.put("request", read("test:build-request:example:scripts/menu.lua"));
        answer.put("invalid", read("not-a-reference"));
        answer.put("empty", read("command_system:"));
        answer.put("unknown", read("absent_file_handle:scripts/main.lua"));
        answer.put("round", (long) ++rounds);
        result = answer;
    }

    private DataObject read(String reference) {
        return builds.read(reference).toCompletableFuture().orTimeout(10, TimeUnit.SECONDS).join();
    }

    @RegisterDataBridge
    private CompletionStage<DataObject> read(DataTable table, DataObject ignored) {
        var ready = result;
        var reply = ready == null ? new org.blackhuhu.commandsystem.util.data_object.DataObject() : ready.copy();
        return CompletableFuture.completedStage(reply);
    }

    @Version("1") @RegisterDataHandle(value = KEY, localOnly = true)
    public static final class Output {
        public static DataHandle getHandle(DataTable table, DataObject request) {
            var module = table.bridges(KEY, BuildProbe.class);
            return table.handle(Map.of("read", module.wrap("read", () -> true, data -> data == null)));
        }
    }

    /** 两端声明同一个共享成品。计数只用于确认单人游戏中没有重复写入同一文件。 */
    @Version("1") @RegisterDatabase("test:summary")
    public static final class Summary implements DataStorage, BakeFunction {
        private static final String PRODUCT = "summary.plainfile";
        private static final AtomicLong WRITES = new AtomicLong();
        private final Path source = build.ROOT.resolve(FMLPaths.CONFIGDIR.get()).resolve("shared/test.lua");
        private StorageChanges changes;

        @Override public boolean has(String key, Class<?> type, Class<?>... more) { return false; }
        @Override public void init(DataObject shared) {
            changes = shared.get(CHANGES).orElseThrow().toJava(StorageChanges.class);
        }
        @Override public List<Path> getSources() { return List.of(source); }

        @Override @Bake(product = PRODUCT)
        public void bake(BakePort port) {
            try {
                var path = build.BAKE.resolve(FMLPaths.CONFIGDIR.get()).resolve(PRODUCT);
                Files.writeString(path, Files.readString(source).toUpperCase(Locale.ROOT));
                WRITES.incrementAndGet();
            } catch (IOException failure) { throw new UncheckedIOException(failure); }
        }

        @RegisterDataBridge
        private CompletionStage<DataObject> summary(DataTable table, DataObject ignored, DirtyMarkTransfer dirty) {
            return changes.readBaked("bake", dirty).thenApply(result -> {
                if (result.get("errorCode").isEmpty()) result.put("writes", WRITES.get());
                return result;
            });
        }
    }

    @Version("1") @RegisterDataHandle(value = "test:summary", localOnly = true)
    public static final class SummaryOutput {
        public static DataHandle getHandle(DataTable table, DataObject request) {
            var module = table.bridges("test:summary", Summary.class);
            return table.handle(Map.of("read", module.wrap("summary", () -> true, data -> data == null)));
        }
    }

    @Version("1") @RegisterDataHandle(value = "test:build-request", localOnly = true)
    public static final class Request {
        public static DataHandle getHandle(DataTable table, DataObject request) {
            if (request == null || request.values().size() != 1 || request.get("request").isEmpty())
                return table.handle(Map.of());
            String path = request.get("request").orElseThrow().toJava(String.class);
            var module = table.bridges(KEY, BuildProbe.class);
            return table.handle(Map.of("read", module.wrap((storage, view, data) -> view.getDataNode(KEY)
                    .thenApply(node -> new org.blackhuhu.commandsystem.util.data_object.DataObject(
                            Map.of("request", path, "system", node.isSystem()))), () -> true, data -> data == null)));
        }
    }
}

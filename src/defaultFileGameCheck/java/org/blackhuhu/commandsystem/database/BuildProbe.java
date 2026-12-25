package org.blackhuhu.commandsystem.database;

import org.blackhuhu.commandsystem.api.database.annotation.RegisterDataBridge;
import org.blackhuhu.commandsystem.api.database.cache.BakeFunction;
import org.blackhuhu.commandsystem.api.database.cache.BakePort;
import org.blackhuhu.commandsystem.api.database.file.BuildReader;
import org.blackhuhu.commandsystem.api.database.file.RegisterFileCodec;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.subsystem.file_save.Config;
import org.blackhuhu.commandsystem.api.subsystem.file_save.ConfigWriter;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.Bake;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDatabase;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.file.DefaultBuild;
import org.blackhuhu.commandsystem.subsystem.file_reader_write.TextFileReader;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;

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
    private volatile long commandWrites;

    @Bake
    private void commandProbe(BakePort port) { port.submit(ignored -> commandWrites++); }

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
        reply.put("commandWrites", commandWrites);
        return CompletableFuture.completedStage(reply);
    }

    @Version("1") @RegisterDataHandle(value = KEY, localOnly = true)
    public static final class Output {
        public static DataHandle getHandle(DataTable table, DataObject request) {
            var module = table.bridges(KEY, BuildProbe.class);
            return table.handle(Map.of("read", module.wrap("read", () -> true, data -> data == null)));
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

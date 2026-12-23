package org.blackhuhu.commandsystem.database;

import org.blackhuhu.commandsystem.api.backend.CommandFrame;
import org.blackhuhu.commandsystem.api.database.annotation.RegisterDataBridge;
import org.blackhuhu.commandsystem.api.database.file.RegisterFileCodec;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.luaRef;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDatabase;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.file_reader_write.TextFileReader;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** 仅测试源集加载。模拟持有 Ref 的本端业务，按键读取并由权限桥持有脏标记。 */
@Version("1")
@RegisterDatabase("test:lua-value")
public final class LuaValueProbe implements DataStorage {
    @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }

    /** 保留原来的 Lua 文本读取，仅让指定测试依赖暂停。计数和放行也通过 command_system 读取。 */
    @Version("2.0") @RegisterFileCodec("lua")
    public static final class ReloadReader extends TextFileReader {
        private static final class Gate {
            final AtomicInteger reads = new AtomicInteger();
            final CompletableFuture<Void> resume = new CompletableFuture<>();
        }
        private final Map<Path, Gate> gates = new ConcurrentHashMap<>();

        @Override public DataObject read(Path file) throws IOException {
            var data = super.read(file);
            var dir = file.toAbsolutePath().getParent();
            if (!dir.getParent().endsWith("lua-check")) return data;
            var gate = gates.computeIfAbsent(dir, ignored -> new Gate());
            if (file.endsWith("paused.lua")
                    && data.get("content").orElseThrow().toJava(String.class).startsWith("-- pause")) {
                gate.reads.incrementAndGet();
                gate.resume.orTimeout(10, TimeUnit.SECONDS).join();
            } else if (file.endsWith("count.lua")) data.put("reads", (long) gate.reads.get());
            else if (file.endsWith("resume.lua")) gate.resume.complete(null);
            return data;
        }
    }

    @RegisterDataBridge
    private CompletionStage<DataObject> read(DataTable table, DataObject request, DirtyMarkTransfer dirty) {
        var ref = request.get("ref").orElseThrow().toJava(luaRef.class);
        String key = request.get("key").orElseThrow().toJava(String.class);
        return ref.get(key, dirty).thenApply(value -> value.map(v -> v.toJava(DataObject.class))
                .orElseGet(org.blackhuhu.commandsystem.util.data_object.DataObject::new));
    }

    /** 模拟业务错误地将指令上下文装进结果，检查交付边界。 */
    @RegisterDataBridge
    private CompletionStage<DataObject> command(DataTable table, DataObject input) {
        CommandFrame frame = new CommandFrame() {
            @Override public CallIdentity getIdentity() { throw new AssertionError("不应查询指令身份"); }
            @Override public CompletionStage<DataObject> call(String input) { throw new AssertionError("不应执行指令"); }
        };
        DataObject data = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("frame", frame));
        if ("nested".equals(input.get("format").orElseThrow().toJava(String.class)))
            data = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("child", data));
        return CompletableFuture.completedStage(data);
    }

    @Version("1") @RegisterDataHandle(value = "test:command-frame", localOnly = true)
    public static final class CommandProbe {
        public static DataHandle getHandle(DataTable table, DataObject request) {
            var values = table.bridges("test:lua-value", LuaValueProbe.class);
            return table.handle(Map.of("read", values.wrap("command", () -> true)));
        }
    }

    @Version("1")
    @RegisterDataHandle(value = "test:lua-value", localOnly = true)
    public static final class Handle {
        public static DataHandle getHandle(DataTable table, DataObject request) {
            var values = table.bridges("test:lua-value", LuaValueProbe.class);
            return table.handle(Map.of("read", values.watch((storage, active, mark) ->
                    storage.read(active, request, mark), () -> true)));
        }
    }
}

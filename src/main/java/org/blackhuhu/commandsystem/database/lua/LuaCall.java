package org.blackhuhu.commandsystem.database.lua;

import org.blackhuhu.commandsystem.api.subsystem.lua.LuaFrame;
import org.blackhuhu.commandsystem.api.subsystem.lua.LuaSlice;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.luaRef;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.backend.command.CommandScope;
import org.blackhuhu.commandsystem.subsystem.lua.LuaCodeLibrary.Page;
import org.blackhuhu.commandsystem.subsystem.lua.LuaEnvironment;
import org.blackhuhu.commandsystem.subsystem.lua.LuaScheduler;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** 归属于单个 Ref 的调用。只在实际准备执行时创建协程，现场不写入快照。 */
final class LuaCall {
    final UUID id;
    final List<String> imports;
    final String function;
    final List<ValueContainer> arguments;
    final CompletableFuture<List<ValueContainer>> result = new CompletableFuture<>();
    // 既有存档中的来源信息只做内部往返保存，不能由玩家提供或读取。
    private final DataObject origin;
    // 仅本次运行的能力，不参与 snapshot。重建的待执行帧没有旧连接或旧指令的授权。
    CommandScope commands = CommandScope.UNBOUND;
    LuaSlice.Hosts hosts;
    LuaReads reads;
    private volatile boolean cancelled;
    // 重启恢复的帧已有有效记录。新调用必须等代码页绑定成功才能写入世界。
    private final boolean restored;
    boolean started;
    Page page;
    LuaScheduler.Job job;
    private LuaSlice slice;
    Map<String, DataObject> fields;

    LuaCall(List<String> imports, String function, List<ValueContainer> args) {
        this(UUID.randomUUID(), null, imports, function, LuaData.copyArgs(args), false);
    }

    private LuaCall(UUID id, DataObject origin, List<String> imports, String function,
                    List<ValueContainer> args, boolean restored) {
        this.id = id;
        this.origin = origin;
        this.restored = restored;
        this.imports = List.copyOf(imports);
        if (function.isBlank() || imports.stream().anyMatch(String::isBlank))
            throw new IllegalArgumentException("函数名和导入别名不能为空");
        this.function = function;
        arguments = List.copyOf(args);
    }

    boolean recoverable() { return restored || page != null; }

    boolean needsRestore() { return restored && !started && page == null; }

    LuaSlice prepare(LuaEnvironment environment, Map<String, DataObject> fields) {
        if (page == null) throw new IllegalStateException("Lua 代码页尚未就绪");
        this.fields = fields;
        if (slice == null) slice = environment.prepare(page, function, arguments,
                fields.getOrDefault(page.path(), LuaData.object(Map.of())),
                reads == null ? null : new LuaEnvironment.Observer(reads.mark(),
                        (path, key) -> reads.read(path, key, this.fields)));
        slice.refresh(fields, hosts);
        return slice;
    }

    Map<String, DataObject> changes() { return slice.changes(); }

    boolean active() { return !cancelled && !result.isDone(); }

    void cancelSlice() {
        cancelled = true;
        if (job != null) job.cancel();
    }

    /** 独立视图不捕获 LuaCall、参数、代码页或宿主上下文。 */
    private record FrameView(UUID id, luaRef owner) implements LuaFrame {
        @Override public UUID getCallId() { return id; }
        @Override public luaRef getRef() { return owner; }
    }

    LuaFrame view(luaRef owner) {
        return new FrameView(id, owner);
    }

    DataObject snapshot() {
        var data = LuaData.object(Map.of("id", id, "function", function, "started", started,
                "imports", LuaData.positions(imports), "args", LuaData.positions(arguments)));
        if (origin != null) data.put("origin", origin);
        return data;
    }

    static LuaCall restore(DataObject data) {
        var restored = new LuaCall(data.get("id").orElseThrow().toJava(UUID.class),
                data.get("origin").map(v -> v.toJava(DataObject.class)).orElse(null),
                LuaData.values(LuaData.child(data, "imports")).stream().map(v -> v.toJava(String.class)).toList(),
                LuaData.text(data, "function"), LuaData.values(LuaData.child(data, "args")), true);
        // 旧快照没有记录执行位置，不能推断它还没有调用过带副作用的宿主。
        restored.started = data.get("started").map(value -> value.toJava(Boolean.class)).orElse(true);
        return restored;
    }
}

package org.blackhuhu.commandsystem.database.lua;

import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.subsystem.lua.LuaSlice;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.blackhuhu.commandsystem.subsystem.lua.LuaKernelChecks;

import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/** 隔离游戏专用的本端业务。只接受本次绑定下已经登记的调用，返回纯数据的验证结果。 */
@Version("1.0")
@RegisterDataHandle(value = "test:lua-kernel", localOnly = true)
public final class LuaKernelProbe {
    private Supplier<DataObject> delayed;

    public static DataHandle getHandle(DataTable table, DataObject input) {
        var owner = (AccountTable) table;
        var probe = new LuaKernelProbe();
        var lua = table.bridges(LuaStorage.KEY, LuaStorage.class);
        return table.handle(Map.of("read", lua.watch((storage, active, dirty) ->
                CompletableFuture.supplyAsync(() -> probe.inspect(owner, input), Thread::startVirtualThread), () -> true)));
    }

    private synchronized DataObject inspect(AccountTable owner, DataObject input) {
        if (delayed != null) return delayed.get();
        var slices = new ArrayList<LuaSlice>();
        var frames = input.get("frames").orElseThrow().toJava(DataObject.class);
        for (var field : frames.values().values()) {
            var frame = field.toJava(DataObject.class);
            var ref = frame.get("ref").orElseThrow().toJava(LuaInstance.View.class);
            var id = frame.get("id").orElseThrow().toJava(UUID.class);
            slices.add(ref.prepare(owner, id));
        }
        var mode = input.get("mode").orElseThrow().toJava(String.class);
        if ("late".equals(mode)) {
            delayed = LuaKernelChecks.delay(slices.getFirst());
            return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("waiting", true));
        }
        return LuaKernelChecks.verify(mode, slices);
    }
}

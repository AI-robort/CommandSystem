package org.blackhuhu.commandsystem.database.lua;

import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.subsystem.lua.RegisterLuaFunction;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.LuaFunction;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.lua.LuaFunctions;
import org.blackhuhu.commandsystem.util.Side;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;

/** 只在隔离游戏中注册。结果只交付声明状态和构造次数，调用方拿不到宿主或注册表。 */
@Version("1.0") @RegisterDataHandle(value = "test:lua-functions", localOnly = true)
public final class LuaFunctionProbe {
    private static final AtomicInteger direct = new AtomicInteger();
    private static final AtomicInteger groups = new AtomicInteger();

    @Version("1.0") @RegisterLuaFunction("probeSingle")
    public static final class Single implements LuaFunction {
        public Single() { direct.incrementAndGet(); }

        @Override public CompletionStage<List<ValueContainer>> function(List<ValueContainer> args) {
            throw new AssertionError("解析阶段执行了 Java 方法");
        }
    }

    @Version("1.9") @RegisterLuaFunction("probe")
    public static final class Losing {
        private Losing(String noDefaultConstructor) { throw new AssertionError("装配了落选版本"); }
    }

    @Version("1.10") @RegisterLuaFunction("probe")
    public static final class Group {
        public Group() { groups.incrementAndGet(); }

        @RegisterLuaFunction
        private CompletionStage<List<ValueContainer>> first(List<ValueContainer> args) {
            throw new AssertionError("解析阶段执行了组内方法");
        }

        @RegisterLuaFunction("renamed")
        private CompletableFuture<List<ValueContainer>> second(List<ValueContainer> args) {
            throw new AssertionError("解析阶段执行了组内方法");
        }

        @RegisterLuaFunction(side = Side.CLIENT)
        private CompletionStage<List<ValueContainer>> clientOnly(List<ValueContainer> args) {
            throw new AssertionError("解析阶段执行了客户端方法");
        }
    }

    public static DataHandle getHandle(DataTable table, DataObject input) {
        var lua = table.bridges(LuaStorage.KEY, LuaStorage.class);
        return table.handle(Map.of("read", lua.watch((storage, view, dirty) ->
                CompletableFuture.completedStage(inspect(storage.functions())), () -> true)));
    }

    private static DataObject inspect(LuaFunctions functions) {
        boolean declared = functions.has("probe.first") && functions.has("probe.renamed")
                && functions.has("probeSingle") && !functions.has("probe.second");
        int beforeGroup = groups.get();
        int beforeDirect = direct.get();
        var single = functions.resolve("probeSingle").orElseThrow();
        var first = functions.resolve("probe.first").orElseThrow();
        var renamed = functions.resolve("probe.renamed").orElseThrow();
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of(
                "declared", declared, "client", functions.has("probe.clientOnly"),
                "beforeGroup", (long) beforeGroup, "beforeDirect", (long) beforeDirect,
                "groups", (long) groups.get(), "direct", (long) direct.get(),
                "reused", first == functions.resolve("probe.first").orElseThrow()
                        && single == functions.resolve("probeSingle").orElseThrow() && first != renamed));
    }
}

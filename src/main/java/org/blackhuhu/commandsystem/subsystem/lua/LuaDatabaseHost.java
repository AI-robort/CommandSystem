package org.blackhuhu.commandsystem.subsystem.lua;

import org.blackhuhu.commandsystem.api.subsystem.lua.LuaSlice.Hosts;
import org.blackhuhu.commandsystem.api.subsystem.lua.RegisterLuaFunction;
import org.blackhuhu.commandsystem.api.subsystem.lua.RegisterLuaHost;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.PermissionBridge;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.LuaFunction;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;
import org.jetbrains.annotations.ApiStatus;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** 无状态的注册宿主。权限和本次查询的订阅者跟随调用帧，脚本不能指定玩家身份。 */
@Version("1.0")
@RegisterLuaHost("db")
public final class LuaDatabaseHost {
    private record Access(Hosts functions, WeakReference<AccountTable> issuer, BooleanSupplier live,
                          Consumer<PermissionBridge> queries) implements Hosts {
        @Override public boolean hasGroup(String name) { return functions.hasGroup(name); }
        @Override public LuaFunction find(String name) { return functions.find(name); }
    }

    @ApiStatus.Internal
    public static Hosts bind(Hosts functions, WeakReference<AccountTable> issuer, BooleanSupplier live,
                             Consumer<PermissionBridge> queries) {
        return new Access(functions, issuer, live, queries);
    }

    @RegisterLuaFunction
    private CompletionStage<List<ValueContainer>> read(List<ValueContainer> args) { return invoke(args, false); }

    @RegisterLuaFunction(side = Side.CLIENT)
    private CompletionStage<List<ValueContainer>> remote(List<ValueContainer> args) { return invoke(args, true); }

    private static DataObject object(List<ValueContainer> args, int i) {
        if (i >= args.size() || args.get(i).current().isNull()) return null;
        if (!DataTypes.OBJECT.equals(args.get(i).current().type())) throw new IllegalArgumentException("需要表参数");
        return args.get(i).toJava(DataObject.class);
    }

    private static CompletionStage<List<ValueContainer>> invoke(List<ValueContainer> args, boolean remote) {
        var slice = LuaSlice.current();
        if (slice == null || !(slice.hosts instanceof Access access)) return error("FORBIDDEN");
        var issuer = access.issuer().get();
        if (issuer == null || !issuer.valid() || !access.live().getAsBoolean()) return error("REAPPLY");
        if (args.size() < 2 || args.size() > 4 || !DataTypes.STRING.equals(args.get(0).current().type())
                || !DataTypes.STRING.equals(args.get(1).current().type())) return error("INVALID_ARGUMENT");
        try {
            String key = args.get(0).toJava(String.class);
            String method = args.get(1).toJava(String.class);
            if (key.isBlank() || method.isBlank()) return error("INVALID_ARGUMENT");
            var request = object(args, 2);
            var input = object(args, 3);
            var handle = remote ? issuer.issueRemote(key, request) : issuer.issueLocal(key, request);
            var bridge = handle.getBridges().get(method);
            return handle.get(method, input).thenApply(answer -> {
                if (!access.live().getAsBoolean() || !issuer.valid()) return LuaValues.errorReply("REAPPLY");
                if (bridge != null && access.queries() != null) {
                    // 建号可能恰好发生在第一次读的途中。旧镜像的失效信号也必须交给加载器。
                    boolean revoked = answer.get("errorCode").filter(v -> !v.current().isNull())
                            .map(v -> v.toJava(Object.class)).filter("REAPPLY"::equals).isPresent();
                    if (!IssuedHandle.failed(answer) || revoked) access.queries().accept(bridge);
                }
                return LuaValues.reply(answer);
            });
        } catch (IllegalArgumentException invalid) {
            return error("INVALID_ARGUMENT");
        } catch (IllegalStateException revoked) {
            return error("REAPPLY");
        }
    }

    private static CompletionStage<List<ValueContainer>> error(String code) {
        return CompletableFuture.completedStage(LuaValues.errorReply(code));
    }
}

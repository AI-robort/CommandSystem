package org.blackhuhu.commandsystem.database;

import net.neoforged.neoforge.server.ServerLifecycleHooks;
import org.blackhuhu.commandsystem.api.database.annotation.RegisterDataBridge;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDatabase;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;

@RegisterDatabase(AccountGameProbe.KEY) @Version("1")
public final class AccountGameProbe implements DataStorage {
    static final String KEY = "test:profile/root";
    static final AtomicInteger starts = new AtomicInteger();
    static final AtomicInteger stops = new AtomicInteger();
    static volatile boolean wrongThread;
    private volatile String title = "original";

    @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }

    @Override public void start(DataNode node) {
        if (!ServerLifecycleHooks.getCurrentServer().isSameThread()) wrongThread = true;
        starts.incrementAndGet();
    }

    @Override public CompletionStage<Void> stop(DataNode node) {
        if (node.hasWorld()) {
            if (!Thread.currentThread().isVirtual()) wrongThread = true;
            node.put("stopped", number(1));
            stops.incrementAndGet();
        }
        return CompletableFuture.completedFuture(null);
    }

    @RegisterDataBridge("value")
    private CompletionStage<DataObject> read(DataTable table, DataObject request, DirtyMarkTransfer mark) {
        return table.getDataNode(KEY).thenApply(node -> {
            var result = node.get().orElseGet(() -> number(0));
            result.put("stopped", node.get("stopped").isPresent());
            result.put("system", node.isSystem());
            result.put("title", title);
            return result;
        });
    }

    @RegisterDataBridge
    private CompletionStage<DataObject> rename(DataTable table, DataObject input) {
        title = input.get("title").orElseThrow().toJava(String.class);
        table.markSharedDirty(KEY);
        return CompletableFuture.completedFuture(input);
    }

    @RegisterDataBridge
    private CompletionStage<DataObject> set(DataTable table, DataObject input) {
        return table.getDataNode(KEY).thenApply(node -> { node.put(input); return input; });
    }

    @RegisterDataBridge
    private CompletionStage<DataObject> echo(DataTable table, DataObject input) {
        return CompletableFuture.completedFuture(input);
    }

    @RegisterDataHandle(KEY) @Version("1")
    public static final class Handle {
        public static DataHandle getHandle(DataTable table, DataObject request) {
            if (table instanceof AccountTable issuer && issuer.publicOnly()) return issuer.emptyRead();
            var profile = table.bridges(KEY, AccountGameProbe.class);
            if (request != null && request.get("viewOnly").isPresent())
                return table.handle(Map.of("read", profile.wrap("value", () -> true)));
            return table.handle(Map.of("read", profile.wrap("value", () -> true),
                    "write", profile.wrap("set", () -> true, input -> input != null && input.get("value").isPresent()),
                    "rename", profile.wrap("rename", () -> true, input -> input != null && input.get("title").isPresent()),
                    "echo", profile.wrap("echo", () -> true)));
        }
    }

    /** 测试世界的管理员显式建立账号。此入口只装入游戏测试，玩家和远端均不能申请。 */
    @RegisterDataHandle(value = "test:provision", side = Side.SERVER, localOnly = true) @Version("1")
    public static final class Provision {
        public static DataHandle getHandle(DataTable table, DataObject request) {
            if (!(table instanceof AccountTable issuer) || !(issuer.commandIdentity() instanceof CallIdentity.SystemIdentity))
                return table.handle(Map.of());
            var profile = table.bridges(KEY, AccountGameProbe.class);
            return table.handle(Map.of("create", profile.wrap("create", () -> true,
                    data -> data != null && data.get("player").isPresent())));
        }
    }

    @RegisterDataBridge
    private CompletionStage<DataObject> create(DataTable table, DataObject input) {
        var player = input.get("player").orElseThrow().toJava(UUID.class);
        boolean created = ServerAccountManager.getInstance().createAccount(() -> player);
        return CompletableFuture.completedStage(new org.blackhuhu.commandsystem.util.data_object.DataObject(
                Map.of("created", created)));
    }

    static CompletionStage<Void> provision(UUID player) {
        var request = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("player", player));
        return ServerAccountManager.getInstance().call(new CallIdentity.SystemIdentity() {}, "test:provision", null)
                .get("create", request).thenAccept(result -> check(flag(result, "created"), "登录或查看数据时已创建账号"));
    }

    static DataObject number(long value) {
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("value", value));
    }

    static long value(DataObject answer) {
        if (answer.get("errorCode").isPresent())
            throw new AssertionError(answer.get("errorCode").orElseThrow().toJava(String.class));
        return answer.get("value").orElseThrow().toJava(Long.class);
    }

    static boolean flag(DataObject answer, String key) { return answer.get(key).orElseThrow().toJava(Boolean.class); }

    static void check(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}

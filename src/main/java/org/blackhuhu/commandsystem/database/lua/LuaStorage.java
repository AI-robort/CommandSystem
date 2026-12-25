package org.blackhuhu.commandsystem.database.lua;

import org.blackhuhu.commandsystem.api.database.annotation.RegisterDataBridge;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.luaRef;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDatabase;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.backend.BackendRegistryImpl;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.database.registry.RegisteredChildren;
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.blackhuhu.commandsystem.subsystem.lua.LuaCodeLibrary;
import org.blackhuhu.commandsystem.subsystem.lua.LuaFunctions;
import org.jetbrains.annotations.ApiStatus;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;

/** 逻辑端只共享 Lua 代码库，账号实例、私有数据及帧全部由对应的 DataNode 持有。 */
@Version("1.0")
@RegisterDatabase(LuaStorage.KEY)
public final class LuaStorage implements DataStorage {
    static final String KEY = "lua_instance";
    private static final String ACCOUNT = "luaAccount";
    private final CompletableFuture<Void> released = new CompletableFuture<>();
    private LuaCodeLibrary library;

    @Override public void init(DataObject shared) {
        var children = shared.get(CHILDREN).orElseThrow().toJava(RegisteredChildren.class);
        if (library == null) library = BackendRegistryImpl.bindLua(children.side(), released);
    }

    LuaFunctions functions() { return library.functions(); }

    @Override public boolean has(String key, Class<?> type, Class<?>... required) {
        if (key.isBlank() || !type.isInterface()) throw new IllegalArgumentException("需要有效的键和接口");
        for (var contract : required)
            if (!contract.isInterface()) throw new IllegalArgumentException("需要接口类型");
        return false;
    }

    @Override public void load(DataNode node, DataObject initial) {
        node.putLocal(ACCOUNT, new LuaAccount(node, library));
    }

    private static LuaAccount account(DataNode node) {
        return node.local(ACCOUNT).orElseThrow().toJava(LuaAccount.class);
    }

    /** 由外层快照负责刷新和释放的实例。内部凭证不接受调用方指定 ID，也不绕过本端签发。 */
    private record Snapshot(luaRef previous) {}

    @ApiStatus.Internal
    public static DataHandle forSnapshot(AccountTable issuer, String path, luaRef previous) {
        return issuer.issueLocal(KEY, LuaData.object(Map.of("path", path, "creation", new Snapshot(previous))));
    }

    @Override public void start(DataNode node) { account(node).start(); }

    @Override public CompletionStage<Void> stop(DataNode node) {
        return account(node).stop();
    }

    @Override public void saveOnRelease() {
        library.clear();
        released.complete(null);
    }

    static Throwable cause(Throwable error) {
        while (error instanceof CompletionException && error.getCause() != null) error = error.getCause();
        return error;
    }

    @RegisterDataBridge
    private CompletionStage<DataObject> read(DataTable table, DataObject input, DirtyMarkTransfer dirty) {
        var request = input.get("request").orElseThrow().toJava(Request.class);
        var active = (AccountTable) table;
        return active.getDataNode(KEY).thenCompose(node -> account(node).read(active, node, request, dirty))
                .exceptionally(failure -> {
                    Throwable cause = cause(failure);
                    if (cause instanceof LuaCodeLibrary.Failure error)
                        return IssuedHandle.error(error.code).withLocal("detail", error.getMessage());
                    if (cause instanceof IllegalStateException || !active.valid()) return IssuedHandle.error("REAPPLY");
                    if (cause instanceof IllegalArgumentException) return IssuedHandle.error("INVALID_INPUT");
                    throw new CompletionException(cause);
                });
    }

    /** 一次签发可多次读。没有指定 ID 时每次分配，不能把上一次的 Ref 缓存在句柄内。 */
    static final class Request {
        final AccountTable issuer;
        final LuaCodeLibrary.Source source;
        final String id;
        final luaRef.Creation creation;
        final boolean pinned;
        final luaRef previous;
        private DirtyMarkTransfer.Link subscription;
        private volatile long serial;

        Request(AccountTable issuer, String path, String id, luaRef.Creation creation, Snapshot snapshot) {
            this.issuer = issuer;
            this.source = new LuaCodeLibrary.Source(issuer, path);
            this.id = id;
            this.creation = creation;
            pinned = snapshot != null;
            previous = pinned ? snapshot.previous : null;
        }

        synchronized void observe(LuaInstance ref, BooleanSupplier access, DirtyMarkTransfer dirty) {
            long generation = ++serial;
            subscription = new DirtyMarkTransfer.Link(dirty, () -> serial == generation && access.getAsBoolean());
            ref.updates.watch(subscription.source());
            subscription.activate();
        }
    }

    @Version("1.0")
    @RegisterDataHandle(value = KEY, localOnly = true)
    public static final class Handle {
        private static final Set<String> FIELDS = Set.of("path", "luaID", "creation");

        public static DataHandle getHandle(DataTable table, DataObject input) {
            if (!(table instanceof AccountTable issuer) || input == null || !FIELDS.containsAll(input.values().keySet()))
                return table.handle(Map.of());
            try {
                String path = input.get("path").orElseThrow().toJava(String.class);
                String id = input.get("luaID").map(field -> field.toJava(String.class)).orElse(null);
                if (id != null && (id.isBlank() || !id.equals(id.strip()) || id.indexOf('\0') >= 0
                        || id.indexOf('\\') >= 0 || id.startsWith("/") || id.matches("(^|.*/)\\.{1,2}(/.*|$)")))
                    return table.handle(Map.of());
                var marker = input.get("creation").map(field -> field.toJava(Object.class)).orElse(null);
                Snapshot snapshot = marker instanceof Snapshot pin ? pin : null;
                if (snapshot != null && id != null) return table.handle(Map.of());
                var creation = snapshot != null ? luaRef.Creation.AUTOMATIC : input.get("creation").map(field -> {
                    Object value = field.toJava(Object.class);
                    return value instanceof luaRef.Creation mode ? mode
                            : luaRef.Creation.valueOf(field.toJava(String.class).toUpperCase(Locale.ROOT));
                }).orElse(luaRef.Creation.MANUAL);
                if (issuer.publicOnly()) return issuer.emptyRead();
                var request = new Request(issuer, path, id, creation, snapshot);
                var bound = LuaData.object(Map.of("request", request));
                var storage = table.bridges(KEY, LuaStorage.class);
                return table.handle(Map.of("read", storage.watch((lua, active, mark) ->
                        lua.read(active, bound, mark), () -> true)));
            } catch (IllegalArgumentException | java.util.NoSuchElementException invalid) {
                return table.handle(Map.of());
            }
        }
    }
}

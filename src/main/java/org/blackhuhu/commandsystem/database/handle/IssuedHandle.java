package org.blackhuhu.commandsystem.database.handle;

import org.blackhuhu.commandsystem.api.database.registry.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.annotation.RegisterDataHandle.Caller;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.PermissionBridge;
import org.blackhuhu.commandsystem.backend.command.CommandScope;
import org.jetbrains.annotations.ApiStatus;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** 一次签发的只读操作表。错误状态与调用某个操作时的业务错误分开。 */
@ApiStatus.Internal
public final class IssuedHandle implements DataHandle {
    private static final System.Logger LOG = System.getLogger(IssuedHandle.class.getName());
    private final Map<String, PermissionBridge> operations;
    private final String rejection;

    private IssuedHandle(Map<String, ? extends PermissionBridge> granted, String rejection) {
        this.operations = Collections.unmodifiableMap(new LinkedHashMap<>(granted));
        this.rejection = rejection;
    }

    public static DataHandle of(Map<String, ? extends PermissionBridge> granted) {
        return granted.isEmpty() ? reject("FORBIDDEN") : new IssuedHandle(granted, null);
    }

    public static DataHandle reject(String code) { return new IssuedHandle(Map.of(), code); }

    public static DataHandle issue(DatabaseRegistry registry, DataTable table, String key, DataObject request,
                                   boolean remote) {
        if (key == null || key.isBlank()) return reject("UNKNOWN_HANDLE");
        try {
            var entry = registry.handles().get(key);
            if (entry == null) return reject("UNKNOWN_HANDLE");
            if (remote && (entry.localOnly() || entry.caller() == Caller.SYSTEM)) return reject("FORBIDDEN");
            var handle = entry.provider().getHandle(table, key, request == null ? null : request.copy());
            if (handle == null) return reject("FORBIDDEN");
            LOG.log(System.Logger.Level.DEBUG, "申请数据库句柄 {0}，状态 {1}", key, handle.key().orElse(errorKey));
            return handle;
        } catch (RuntimeException error) {
            LOG.log(System.Logger.Level.WARNING, "签发数据库句柄失败 " + key, error);
            return reject("FORBIDDEN");
        }
    }

    @Override public Optional<String> key() { return Optional.of(rejection == null ? "200" : errorKey); }
    @Override public Map<String, PermissionBridge> getBridges() { return operations; }

    @Override public CompletionStage<DataObject> get(String key, DataObject data) {
        var bridge = operations.get(key);
        CompletionStage<DataObject> reply;
        try {
            reply = bridge != null ? bridge.call(data) : failure(rejection == null ? "UNKNOWN_BRIDGE" : rejection);
        } catch (RuntimeException failure) {
            reply = CompletableFuture.failedStage(failure);
        }
        return CommandScope.follow(reply);
    }

    public static DataObject error(String code) {
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("errorCode", code));
    }

    public static boolean failed(DataObject data) { return data == null || data.get("errorCode").isPresent(); }
    public static CompletionStage<DataObject> failure(String code) {
        return CompletableFuture.completedStage(error(code));
    }
}

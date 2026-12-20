package org.blackhuhu.commandsystem.database.handle;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.PermissionBridge;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** 一份不可变的操作表，业务键不参与反射查找。 */
public final class IssuedHandle implements DataHandle {
    private final Map<String, PermissionBridge> bridges;
    private final String failure;

    public IssuedHandle(Map<String, ? extends PermissionBridge> bridges) {
        this.bridges = Map.copyOf(bridges);
        this.failure = "DENIED";
    }

    private IssuedHandle(String failure) {
        this.bridges = Map.of();
        this.failure = failure;
    }

    public static DataHandle rejected(String code) {
        return new IssuedHandle(code);
    }

    public static DataObject error(String code) {
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("errorCode", code));
    }

    public static boolean failed(DataObject result) {
        return result == null || result.get("errorCode").isPresent();
    }

    @Override public Map<String, PermissionBridge> getBridges() {
        return bridges;
    }

    @Override public Optional<String> key() {
        return Optional.of(bridges.isEmpty() ? errorKey : "200");
    }

    @Override public CompletionStage<DataObject> get(String key, DataObject data) {
        PermissionBridge bridge = key == null ? null : bridges.get(key);
        if (bridge == null)
            return CompletableFuture.completedFuture(error(bridges.isEmpty() ? failure : "NO_BRIDGE"));
        return bridge.call(data);
    }
}

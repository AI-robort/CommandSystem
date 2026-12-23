package org.blackhuhu.commandsystem.subsystem.control_pack;

import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.PermissionBridge;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.network.database.ClientSession;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** 只属于当前客户端玩家表。持有实际使用的跨端桥，让服务端的置脏通知能到达本地成品。 */
final class ClientPacks {
    private final DataNode owner;
    private final Map<String, PermissionBridge> content = new HashMap<>();
    private PermissionBridge current;
    private volatile String selected;

    ClientPacks(DataNode owner) {
        this.owner = owner;
    }

    private PermissionBridge bridge(DataObject request, String operation) {
        var client = ClientManager.getInstance();
        if (!client.getPlayerAccount().owns(owner)) return null;
        var handle = client.remote().getHandle(ControlPack.KEY, request);
        return client.getPlayerAccount().owns(owner) ? handle.getBridges().get(operation) : null;
    }

    synchronized String knownSelection() {
        return current == null || current.getDirtyMark().getAsBoolean() ? null : selected;
    }

    synchronized CompletionStage<DataObject> current(DirtyMarkTransfer dirty) {
        if (current == null) current = bridge(null, "current");
        if (current == null) return disconnected();
        ClientSession.watch(current, dirty);
        return current.call(null).thenApply(answer -> {
            if (!IssuedHandle.failed(answer)) selected = PackBuild.text(answer, ControlPack.SELECTION);
            return answer;
        });
    }

    CompletionStage<DataObject> select(DataObject input) {
        var write = bridge(null, "select");
        return write == null ? disconnected() : write.call(input);
    }

    synchronized CompletionStage<DataObject> fetch(String key, DirtyMarkTransfer dirty) {
        var read = content.computeIfAbsent(key, feature -> bridge(
                new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("key", feature)), "client"));
        if (read == null) return disconnected();
        ClientSession.watch(read, dirty);
        return read.call(null);
    }

    private static CompletionStage<DataObject> disconnected() {
        return CompletableFuture.completedFuture(IssuedHandle.error("DISCONNECTED"));
    }
}

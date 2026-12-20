package org.blackhuhu.commandsystem.database.table;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.database.bridge.BridgeFactory;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.PermissionBridge;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.file_watch.FileWatchService;
import org.blackhuhu.commandsystem.database.bridge.StorageBridges;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.database.registry.DatabaseRegistryImpl;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/** 表在整个账号生命周期内稳定，不存放当前玩家或本次请求的授权。 */
public final class AccountTable implements DataTable {
    private final DatabaseRegistryImpl registry;
    private final String scope;
    private final FileWatchService watcher;
    private final Map<String, StorageSlot> roots = new ConcurrentHashMap<>();
    private volatile boolean active = true;

    public AccountTable(DatabaseRegistryImpl registry, String scope, FileWatchService watcher) {
        this.registry = registry;
        this.scope = scope;
        this.watcher = watcher;
    }

    public String scope() {
        return scope;
    }

    public boolean active() {
        return active;
    }

    private synchronized StorageSlot root(String key) {
        if (!active) throw new IllegalStateException("数据表已关闭");
        if (key.isBlank()) throw new IllegalArgumentException("存储键为空");
        return roots.computeIfAbsent(key, name -> new StorageSlot(() -> registry.get(name)));
    }

    @Override public CompletionStage<DataStorage> getDataStorage(String key) {
        try {
            return root(key).invoke(CompletableFuture::completedFuture);
        } catch (RuntimeException error) {
            return CompletableFuture.failedFuture(error);
        }
    }

    @Override public List<DataStorage> getInstance() {
        return roots.values().stream().flatMap(StorageSlot::instances).toList();
    }

    @Override public <T extends DataStorage> BridgeFactory<T> bridges(String key, Class<T> type) {
        return new StorageBridges<>(this, root(key), type, watcher, null);
    }

    @Override public DataHandle handle(Map<String, ? extends PermissionBridge> bridges) {
        return new IssuedHandle(bridges);
    }

    @Override public CompletionStage<Void> update(String key, DataObject data) {
        return root(key).update(data);
    }

    /** 表的初始化快照按直属存储键分组。单项更新也可直接使用 update。 */
    @Override public void init(DataObject data) {
        data.values().forEach((key, value) -> update(key, value.toJava(DataObject.class)).toCompletableFuture().join());
    }

    @Override public void markDirty(String key) {
        root(key).markDirty();
    }

    @Override public boolean has(String key, Class<?> type, Class<?>... required) {
        if (key.isBlank()) throw new IllegalArgumentException("存储键为空");
        var contracts = Stream.concat(Stream.of(type), Stream.of(required)).toList();
        for (Class<?> contract : contracts)
            if (!contract.isInterface()) throw new IllegalArgumentException("需要接口类型");
        var slot = roots.get(key);
        var instance = slot == null ? null : slot.instance();
        var declared = instance == null ? registry.storageType(key) : instance.getClass();
        return active && declared != null && contracts.stream().allMatch(c -> c.isAssignableFrom(declared));
    }

    @Override public boolean release(String key) {
        if (!active) return false;
        var slot = roots.get(key);
        return slot != null && slot.release();
    }

    @Override public void saveOnRelease() {
        roots.values().forEach(StorageSlot::save);
    }

    public synchronized CompletionStage<Void> close() {
        active = false;
        return CompletableFuture.allOf(roots.values().stream().map(slot -> slot.close().toCompletableFuture())
                .toArray(CompletableFuture[]::new));
    }
}

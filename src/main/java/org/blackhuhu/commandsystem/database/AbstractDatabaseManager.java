package org.blackhuhu.commandsystem.database;

import org.blackhuhu.commandsystem.api.database.SystemAccount;
import org.blackhuhu.commandsystem.api.database.annotation.RegisterDataHandle.Caller;
import org.blackhuhu.commandsystem.api.database.cache.BakeService;
import org.blackhuhu.commandsystem.api.database.handle.CrossSideHandle;
import org.blackhuhu.commandsystem.api.database.handle.DataHandleProvider;
import org.blackhuhu.commandsystem.api.database.registry.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileRegistry;
import org.blackhuhu.commandsystem.backend.BackendRegistryImpl;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.database.registry.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.blackhuhu.commandsystem.database.table.NodeSnapshot;
import org.blackhuhu.commandsystem.event.FileWatchEvents;
import org.blackhuhu.commandsystem.util.Side;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/** 数据库登记本端存储及其下属方法，烘焙入口由本端后端提供。 */
abstract sealed class AbstractDatabaseManager implements DatabaseRegistry, SystemAccount
        permits ClientManager, ServerAccountManager {
    private final DatabaseRegistryImpl registry;
    private final Side side;

    AbstractDatabaseManager(Side side) {
        this.side = side;
        registry = new DatabaseRegistryImpl(side, this::issueLocal, this::issueRemote, this::issueSystem);
    }

    final AccountTable table(UUID id, boolean system, Map<List<String>, NodeSnapshot> initial, Runnable changed) {
        return new AccountTable(registry, id, system, initial, changed, () -> FileWatchEvents.watcher(side));
    }

    // 服务端必须明确传入身份证，不允许缺失身份时隐式取得系统表。
    DataHandle issueLocal(String key, DataObject data) { return IssuedHandle.reject("FORBIDDEN"); }

    DataHandle issueRemote(String key, DataObject data) { return IssuedHandle.reject("FORBIDDEN"); }

    /** 本端静态配置不借用当前玩家的授权，换号和断连也不会切换系统表。 */
    final DataHandle issueSystem(String key, DataObject data) {
        return IssuedHandle.issue(registry, getSystemAccount(), key, data, false);
    }

    public final DatabaseRegistry getRegistry() { return registry; }
    @Override public final BakeService getBake() { return BackendRegistryImpl.baking(registry); }

    @Override public final <T> List<T> children(Class<T> type, Class<?>... required) {
        return registry.children(type, required);
    }

    @Override public final Map<List<String>, Storage> storages() { return registry.storages(); }
    @Override public final Map<String, Handle> handles() { return registry.handles(); }
    @Override public final FileRegistry fileRegistry() { return registry.fileRegistry(); }

    @Override public final void registerStorage(String key, Class<? extends DataStorage> type) {
        registry.registerStorage(key, type);
    }

    @Override public final void registerFactory(String key, Supplier<? extends DataStorage> factory) {
        registry.registerFactory(key, factory);
    }

    @Override public final void registerHandle(String key, DataHandleProvider provider) {
        registry.registerHandle(key, provider);
    }

    @Override public final void registerHandle(String key, Caller caller, DataHandleProvider provider) {
        registry.registerHandle(key, caller, provider);
    }

    @Override public final CompletionStage<DataStorage> get(String key) { return registry.get(key); }
    @Override public final DataHandle call(String key, DataObject data) { return registry.call(key, data); }
    @Override public final CrossSideHandle remote() { return registry.remote(); }

    final void resourcesChanged() {
        var paths = registry.resourcePaths();
        paths.forEach(path -> registry.changes(path).markDirty());
        BackendRegistryImpl.resourcesChanged(registry, paths);
    }
    final void closeRegistry() { registry.close(); }
}

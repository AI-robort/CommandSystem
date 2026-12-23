package org.blackhuhu.commandsystem.database;

import org.blackhuhu.commandsystem.api.database.SystemAccount;
import org.blackhuhu.commandsystem.api.database.cache.BakeService;
import org.blackhuhu.commandsystem.api.database.handle.CrossSideHandle;
import org.blackhuhu.commandsystem.api.database.handle.DataHandleProvider;
import org.blackhuhu.commandsystem.api.database.registry.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileRegistry;
import org.blackhuhu.commandsystem.database.cache.BakeQueue;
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

/** 每个管理器持有一张注册表和一个烘焙实例，两者随逻辑端一起启停。 */
abstract sealed class AbstractDatabaseManager implements DatabaseRegistry, SystemAccount
        permits ClientManager, ServerAccountManager {
    private final DatabaseRegistryImpl registry;
    private final BakeQueue bake;
    private final Side side;

    AbstractDatabaseManager(Side side) {
        this.side = side;
        registry = new DatabaseRegistryImpl(side, this::issueLocal, this::issueRemote, this::issueSystem);
        bake = new BakeQueue(side, registry);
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
    @Override public final BakeService getBake() { return bake; }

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

    @Override public final CompletionStage<DataStorage> get(String key) { return registry.get(key); }
    @Override public final DataHandle call(String key, DataObject data) { return registry.call(key, data); }
    @Override public final CrossSideHandle remote() { return registry.remote(); }

    // 生成函数仍可能使用本端存储。先在生命周期锁外排空队列，再撤下管理器并释放注册表。
    final void drainBake() { bake.close(); }
    final void resourcesChanged() { bake.resourcesChanged(); }
    final void closeRegistry() { registry.close(); }
}

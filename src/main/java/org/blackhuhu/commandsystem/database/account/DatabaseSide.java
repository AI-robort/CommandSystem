package org.blackhuhu.commandsystem.database.account;

import net.minecraft.util.thread.BlockableEventLoop;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.database.SystemAccount;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.handle.CrossSideHandle;
import org.blackhuhu.commandsystem.api.database.handle.DataHandleProvider;
import org.blackhuhu.commandsystem.api.database.registry.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.file_watch.FileWatchService;
import org.blackhuhu.commandsystem.database.cache.BakeQueue;
import org.blackhuhu.commandsystem.database.cache.SystemBaker;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.blackhuhu.commandsystem.register_list.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.register_list.FileModuleRegister;
import org.blackhuhu.commandsystem.subsystem.file_save.FileRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 每个逻辑端一套注册表、系统账号和烘焙队列。管理器继承的注册方法只转交给同一张注册表。 */
public abstract class DatabaseSide implements DatabaseRegistry, SystemAccount {
    protected final DatabaseRegistryImpl registry;
    protected final Binding system;
    protected final BakeQueue worker;
    protected final SystemBaker baking;
    private final AccountTable.Resources resources;
    private volatile BlockableEventLoop<?> gameThread;

    protected DatabaseSide(Side side, String systemScope, Path config, DataFileReader files, FileWatchService watcher) {
        var modules = new FileRegistryImpl(side, config, files, watcher);
        FileModuleRegister.install(side, modules);
        worker = new BakeQueue(side.directory(), config.resolve("cache").resolve(side.directory()), files);
        registry = new DatabaseRegistryImpl(side, this::localPlayer, side == Side.CLIENT ? this::requestRemote : null, worker);
        resources = new AccountTable.Resources(registry, modules, files, watcher,
                config.resolve("storage").resolve(side.directory()), this::pumpMainThread);
        system = new Binding(newTable(systemScope), this);
        baking = new SystemBaker(registry, system);
    }

    protected Binding localPlayer() { return null; }

    protected final void gameThread(BlockableEventLoop<?> gameThread) {
        this.gameThread = gameThread;
    }

    private void pumpMainThread(BooleanSupplier done) {
        var loop = gameThread;
        if (loop != null && loop.isSameThread()) loop.managedBlock(done);
    }
    protected DataHandle requestRemote(String key, DataObject data) { return IssuedHandle.rejected("DISCONNECTED"); }

    public final DatabaseRegistry getRegistry() { return registry; }
    @Override public final DataTable getSystemAccount() { return system.table(); }
    @Override public final void registerFactory(String key, Supplier<? extends DataStorage> create) {
        registry.registerFactory(key, create);
    }
    @Override public final void registerHandle(String key, DataHandleProvider handle) {
        registry.registerHandle(key, handle);
    }
    @Override public final DataHandle call(String key, DataObject data) { return registry.call(key, data); }
    @Override public final CompletionStage<DataStorage> get(String key) { return registry.get(key); }
    @Override public final CrossSideHandle remote() { return registry.remote(); }

    protected final AccountTable newTable(String scope) {
        return newTable(scope, CompletableFuture.completedFuture(null));
    }

    protected final AccountTable newTable(String scope, CompletableFuture<Void> previousClose) {
        return new AccountTable(resources, scope, previousClose);
    }

    protected final void discardCache(AccountTable table) {
        worker.discard(table.scope());
    }

    protected abstract void close(Consumer<BooleanSupplier> pump);
}

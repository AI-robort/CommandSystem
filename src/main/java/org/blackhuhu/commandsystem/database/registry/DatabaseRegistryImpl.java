package org.blackhuhu.commandsystem.database.registry;

import org.blackhuhu.commandsystem.api.database.handle.CrossSideHandle;
import org.blackhuhu.commandsystem.api.database.handle.DataHandleProvider;
import org.blackhuhu.commandsystem.api.database.annotation.RegisterDataHandle.Caller;
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.blackhuhu.commandsystem.api.database.registry.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileRegistry;
import org.blackhuhu.commandsystem.database.bridge.ChangeSignal;
import org.blackhuhu.commandsystem.database.file.BuildReaderImpl;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.event.FileWatchEvents;
import org.blackhuhu.commandsystem.register_list.DatabaseRegistration;
import org.blackhuhu.commandsystem.register_list.FileModuleRegister;
import org.blackhuhu.commandsystem.register_list.StorageDeclaration;
import org.blackhuhu.commandsystem.util.Side;
import org.jetbrains.annotations.ApiStatus;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;
import java.util.function.BiFunction;

/** 管理器独占的本端运行时。只共享扫描声明，实例、手动登记和生命周期均属于本表。 */
@ApiStatus.Internal
public final class DatabaseRegistryImpl implements DatabaseRegistry, AutoCloseable {
    private final RegisteredChildren roots = new RegisteredChildren(this, List.of());
    private final BiFunction<String, DataObject, DataHandle> issuer;
    private final BiFunction<String, DataObject, DataHandle> systemIssuer;
    private volatile BuildReaderImpl.Sources sources;
    private final CrossSideHandle remote;
    private final Map<List<String>, LazyStorage> storages = new LinkedHashMap<>();
    private final Map<List<String>, SharedChanges> changes = new LinkedHashMap<>();
    private final Side side;
    private final Map<String, Supplier<? extends DataStorage>> factories = new LinkedHashMap<>();
    private final Map<String, CompletableFuture<DataStorage>> loading = new LinkedHashMap<>();
    private final Map<String, Handle> handles = new LinkedHashMap<>();
    private Map<List<String>, Storage> snapshot;
    private Map<String, Handle> handleSnapshot;
    private volatile boolean closed;

    public Side side() { return side; }

    private final FileRegistry files = new FileRegistry() {
        @Override public void register(String key, Class<? extends FileModule> type) {
            add(FileModuleRegister.path(key), type);
        }

        @Override public boolean has(String key) {
            return storages().containsKey(List.of(FileModuleRegister.ROOT, key));
        }
    };

    public DatabaseRegistryImpl(Side side, BiFunction<String, DataObject, DataHandle> issuer, CrossSideHandle remote,
                                BiFunction<String, DataObject, DataHandle> systemIssuer) {
        this.side = side;
        this.issuer = Objects.requireNonNull(issuer);
        this.systemIssuer = Objects.requireNonNull(systemIssuer);
        this.remote = Objects.requireNonNull(remote);
        DatabaseRegistration.install(side,
                (path, declaration) -> storages.put(path, new LazyStorage(declaration, new RegisteredChildren(this, path))),
                (key, entry) -> putHandle(key, entry.provider(), entry.localOnly(), entry.caller()));
    }

    synchronized void publish(Side origin, BuildReaderImpl.Sources next) {
        requireOpen();
        if (origin != side) throw new IllegalArgumentException("资源与数据库的逻辑端不一致");
        sources = next;
    }

    BuildReaderImpl buildReader(SharedChanges owner) {
        return new BuildReaderImpl(owner, () -> sources, this::activeKeys, (key, input) -> {
            try {
                requireOpen();
                return systemIssuer.apply(key, input);
            } catch (IllegalStateException | NoSuchElementException stopped) {
                return IssuedHandle.reject("REAPPLY");
            }
        });
    }

    private synchronized Set<String> activeKeys() {
        return closed ? Set.of() : handles().keySet();
    }

    public synchronized SharedChanges changes(List<String> path) {
        requireOpen();
        return changes.computeIfAbsent(List.copyOf(path), key ->
                new SharedChanges(this, key, () -> FileWatchEvents.watcher(side)));
    }

    void changed(List<String> path) {
        List<Runnable> notify;
        synchronized (this) {
            if (closed) return;
            notify = changes.entrySet().stream().filter(e -> ChangeSignal.related(path, e.getKey()))
                    .map(e -> e.getValue().readers().advance()).toList();
        }
        notify.forEach(Runnable::run);
    }

    public synchronized List<List<String>> resourcePaths() {
        return changes.entrySet().stream().filter(e -> e.getValue().usesResources()).map(Map.Entry::getKey).toList();
    }

    @Override public <T> List<T> children(Class<T> type, Class<?>... required) {
        return roots.children(type, required);
    }

    @Override public synchronized Map<List<String>, Storage> storages() {
        requireOpen();
        if (snapshot == null) snapshot = Collections.unmodifiableMap(new LinkedHashMap<>(storages));
        return snapshot;
    }

    @Override public synchronized Map<String, Handle> handles() {
        requireOpen();
        if (handleSnapshot == null) handleSnapshot = Collections.unmodifiableMap(new LinkedHashMap<>(handles));
        return handleSnapshot;
    }

    @Override public FileRegistry fileRegistry() {
        requireOpen();
        return files;
    }

    @Override public void registerStorage(String key, Class<? extends DataStorage> type) {
        add(List.of(key), type);
    }

    private synchronized void add(List<String> path, Class<? extends DataStorage> type) {
        requireOpen();
        if (path.getLast().isBlank() || storages.containsKey(path)
                || path.size() == 1 && factories.containsKey(path.getFirst()))
            throw new IllegalArgumentException("存储键为空或重复 " + path);
        storages.put(path, new LazyStorage(StorageDeclaration.scan(type, side), new RegisteredChildren(this, path)));
        snapshot = null;
    }

    @Override public synchronized void registerHandle(String key, DataHandleProvider provider) {
        registerHandle(key, Caller.BOTH, provider);
    }

    @Override public synchronized void registerHandle(String key, Caller caller, DataHandleProvider provider) {
        requireOpen();
        if (key.isBlank()) throw new IllegalArgumentException("句柄注册键为空");
        putHandle(key, Objects.requireNonNull(provider), false, Objects.requireNonNull(caller));
    }

    private void putHandle(String key, DataHandleProvider provider, boolean localOnly, Caller caller) {
        handleSnapshot = null;
        handles.put(key, new Handle((table, name, data) -> {
            requireOpen();
            if (caller != Caller.BOTH && (!(table instanceof AccountTable selected) || !selected.allows(caller)))
                return IssuedHandle.reject("FORBIDDEN");
            return provider.getHandle(table, name, data);
        }, localOnly, caller));
    }

    @Override public synchronized void registerFactory(String key, Supplier<? extends DataStorage> factory) {
        requireOpen();
        Objects.requireNonNull(factory, "factory");
        if (key.isBlank()) throw new IllegalArgumentException("存储注册键为空");
        var path = List.of(key);
        var previous = storages.get(path);
        var started = loading.get(key);
        if (started != null && !started.isCompletedExceptionally() || previous != null && !previous.retireUnused())
            throw new IllegalStateException("存储已开始使用 " + key);
        storages.remove(path);
        snapshot = null;
        factories.put(key, factory);
    }

    @Override public synchronized CompletionStage<DataStorage> get(String key) {
        if (closed) return CompletableFuture.failedFuture(new IllegalStateException("数据库注册表已关闭"));
        if (key == null) return CompletableFuture.failedFuture(new NoSuchElementException());
        var current = loading.get(key);
        if (current != null && !current.isCompletedExceptionally()) return current.minimalCompletionStage();
        var storage = storages.get(List.of(key));
        var factory = factories.get(key);
        if (storage == null && factory == null) return CompletableFuture.failedFuture(new NoSuchElementException(key));

        // get 与下属入口共用同一懒加载句柄。普通 Supplier 没有声明类型，首次请求时才调用。
        var result = CompletableFuture.<DataStorage>supplyAsync(() -> {
            requireOpen();
            if (storage != null) return storage.get();
            var supplied = Objects.requireNonNull(factory.get(), "存储工厂返回 null");
            supplied.init(new RegisteredChildren(this, List.of(key)).initData());
            return supplied;
        });
        loading.put(key, result);
        result.whenComplete((value, failure) -> {
            if (failure != null) forget(key, result);
        });
        return result.minimalCompletionStage();
    }

    private synchronized void forget(String key, CompletableFuture<DataStorage> result) {
        loading.remove(key, result);
    }

    @Override public DataHandle call(String key, DataObject data) {
        requireOpen();
        return issuer.apply(key, data);
    }

    @Override public CrossSideHandle remote() {
        requireOpen();
        return remote;
    }

    private void requireOpen() {
        if (closed) throw new IllegalStateException("数据库注册表已关闭");
    }

    @Override public void close() {
        List<CompletableFuture<DataStorage>> supplied;
        synchronized (this) {
            if (closed) return;
            closed = true;
            sources = null;
            changes.values().forEach(SharedChanges::close);
            changes.clear();
            supplied = factories.keySet().stream().map(loading::get).filter(Objects::nonNull).toList();
            loading.clear();
            factories.clear();
            handles.clear();
            handleSnapshot = null;
            snapshot = null;
        }
        // 不在注册表锁内调用业务代码。按类登记的实例由各自的 ModuleHandle 负责释放。
        storages.values().forEach(LazyStorage::close);
        for (var result : supplied) {
            result.thenAccept(storage -> {
                try {
                    storage.saveOnRelease();
                } catch (RuntimeException failure) {
                    System.getLogger(DatabaseRegistryImpl.class.getName()).log(System.Logger.Level.WARNING,
                            "关闭工厂存储失败 " + storage.getClass().getName(), failure);
                }
            });
        }
    }
}

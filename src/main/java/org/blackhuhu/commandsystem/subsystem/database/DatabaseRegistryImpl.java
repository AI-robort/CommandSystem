package org.blackhuhu.commandsystem.subsystem.database;

import net.neoforged.neoforge.common.util.Lazy;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.bridge.DataHandle;
import org.blackhuhu.commandsystem.api.database.bridge.RegisterDataHandle;
import org.blackhuhu.commandsystem.subsystem.database.bridge.BridgeFrames;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.FileRoot;
import org.blackhuhu.commandsystem.api.database.RegistrationPath;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.database.command_system.CacheFiles;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemFiles;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.subsystem.database.cache.CacheImpl;
import org.blackhuhu.commandsystem.subsystem.database.file_source.FileDatabase;
import org.blackhuhu.commandsystem.subsystem.database.file_source.RootFiles;
import org.blackhuhu.commandsystem.subsystem.database.path.PathTree;
import org.blackhuhu.commandsystem.util.infrastructure.RegistrationFactory;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** 本端只登记一份类型和未绑定的读取函数。每个实际存储范围独立持有已访问的句柄。 */
public class DatabaseRegistryImpl implements DatabaseRegistry.WithHandles, AutoCloseable {
    record Getter(String key, boolean watch, DataGetter.Watch<Module, CompletionStage<DataObject>> call,
                  FileProcessor processor) {}

    private static final class Catalog {
        final Map<String, Lazy<Class<? extends Module>>> types = new ConcurrentHashMap<>();
        final Map<String, RegisterDataHandle.Factory<Module>> handles = new ConcurrentHashMap<>();
        final Map<String, PathTree<Getter>> trees = new ConcurrentHashMap<>();
        final FileSystemModule.Registry files = new FileSystemModule.Registry();

        final Set<String> common = ConcurrentHashMap.newKeySet();
        volatile boolean closed;

        Lazy<Class<? extends Module>> entry(String key) {
            var ordinary = types.get(key);
            return ordinary == null ? files.sources.get(key) : ordinary;
        }
    }

    private final Catalog catalog;
    private final boolean owner;
    private final Storage local;
    private boolean initialized;
    private volatile Cache boundCache;
    private volatile FileSystemModule fileSystem;

    protected final FileSystemModule files() {
        var result = fileSystem;
        if (result == null) synchronized (this) {
            result = fileSystem;
            if (result == null) {
                var instance = RegistrationFactory.factory(catalog.files.implementationType()).get();
                result = instance.bind(this, catalog.files);
                fileSystem = result;
            }
        }
        return result;
    }

    public DatabaseRegistryImpl() {
        this(false);
    }

    /** 服务端主表只记录声明，客户端按需创建各自的存储句柄。 */
    protected DatabaseRegistryImpl(boolean server) {
        catalog = new Catalog();
        owner = true;
        local = server ? null : newStorage(DatabasePaths.localCache());
    }

    /** 账号访问入口只共享声明，不能修改主表。 */
    protected DatabaseRegistryImpl(DatabaseRegistryImpl master) {
        catalog = master.catalog;
        owner = false;
        local = null;
    }

    protected boolean valid() {
        return !catalog.closed;
    }

    /** 仅注册桥提供胜出项的声明。独立数据库也能在 init 时按本表补齐目录。 */
    public final synchronized void registerDirectory(RegistrationPath directory) {
        checkOwner();
        if (initialized) throw new IllegalStateException("目录装配已结束");
        catalog.files.directories.add(Objects.requireNonNull(directory));
    }

    /** 只记录相对于 Database 根的目录，同一端各个账号共用声明、独立持有文件和监听。 */
    public final synchronized void registerFileRoot(String key, RegistrationPath directory) {
        checkOwner();
        if (initialized) throw new IllegalStateException("文件根装配已结束");
        String relative = DatabasePaths.relative(directory);
        if (!catalog.files.sources.containsKey(key) || relative.isEmpty()
                || catalog.files.diskRoots.putIfAbsent(key, relative) != null) {
            throw new IllegalArgumentException("文件根声明无效或重复 " + key);
        }
    }

    protected final Storage newStorage(Path directory) {
        return new Storage(directory, catalog.files);
    }

    protected final void checkAccess() {
        if (!valid()) throw new SecurityException("数据库已关闭或账号绑定已失效");
    }

    protected final void checkOwner() {
        checkAccess();
        if (!owner) throw new SecurityException("账号访问入口不能修改主表");
    }

    protected Storage storage(boolean create) {
        checkAccess();
        return local;
    }

    @Override
    public Cache cache() {
        Storage store = storage(true);
        if (local != null) return store.cache;
        // 服务端同一账号可有多个访问入口，每个入口都要单独校验它捕获的绑定。
        Cache view = boundCache;
        if (view == null) {
            synchronized (this) {
                if (boundCache == null) boundCache = store.cache.observed(() -> {}, this::valid);
                view = boundCache;
            }
        }
        return view;
    }

    protected final void resetLocalCache(Path directory) {
        checkOwner();
        local.resetCache(directory);
        local.removeExpiredWatches();
    }

    /** 轮询只提交文件变更通知，不替持有者刷新。 */
    public void pollFileChanges() {
        checkOwner();
        local.pollFileChanges();
    }

    final Supplier<RootFiles> selectedRoot(Storage store, String key) {
        BooleanSupplier valid = storageBinding(store);
        return () -> {
            if (!valid.getAsBoolean()) throw new SecurityException("文件根绑定已失效");
            RootFiles current = store.root(key);
            if (!valid.getAsBoolean()) throw new SecurityException("文件根绑定已失效");
            if (current == null) throw new IllegalArgumentException("未知的文件根 " + key);
            return current;
        };
    }

    @Override
    public FileRoot fileRoot(String source) { return files().fileRoot(source); }

    private BooleanSupplier storageBinding(Storage store) {
        CacheImpl cache = store.cache;
        return () -> valid() && store.cache == cache && !cache.isClosed();
    }

    @Override
    public Optional<Bake.Progress> bakeProgress(String moduleKey) {
        checkKey(moduleKey);
        try {
            Storage store = storage(false);
            StorageSlot slot = store == null ? null : store.existing(moduleKey);
            return slot == null ? Optional.empty() : slot.progress(store.cache);
        } catch (SecurityException expired) {
            return Optional.empty();
        }
    }

    private static void checkKey(String key) {
        if (key.isBlank()) throw new IllegalArgumentException("数据库键不能为空");
    }

    static String prefix(String key) {
        int colon = key.indexOf(':');
        if (colon <= 0 || key.substring(0, colon).isBlank() || key.substring(colon + 1).isBlank()) {
            throw new IllegalArgumentException("数据库读取键应为 注册键:内部键 " + key);
        }
        return key.substring(0, colon);
    }

    @Override
    public synchronized void registerDatabaseMethod(String key, Supplier<Class<? extends Module>> type) {
        checkOwner();
        checkKey(key);
        if (key.indexOf(':') >= 0) throw new IllegalArgumentException("存储键不能含冒号 " + key);
        Objects.requireNonNull(type);
        if (CommandSystemFiles.KEY.equals(key)) {
            if (initialized || fileSystem != null || catalog.files.implementation != null)
                throw new IllegalStateException("文件系统已登记或初始化");
            catalog.files.implementation = type;
            return;
        }
        if (catalog.files.sources.containsKey(key)
                || catalog.types.putIfAbsent(key, Lazy.of(type::get)) != null) {
            throw new IllegalArgumentException("存储键重复 " + key);
        }
    }

    public final synchronized void registerFileSource(String key, Supplier<Class<? extends Module>> type) {
        checkOwner();
        checkKey(key);
        Objects.requireNonNull(type);
        if (initialized) throw new IllegalStateException("文件系统已初始化");
        if (CacheFiles.KEY.equals(key)) {
            if (catalog.files.cache != null) throw new IllegalArgumentException("缓存文件重复注册");
            catalog.files.cache = type;
        } else if (key.contains(":") || CommandSystemFiles.KEY.equals(key) || catalog.types.containsKey(key)
                || catalog.files.sources.putIfAbsent(key, Lazy.of(type::get)) != null) {
            throw new IllegalArgumentException("文件来源键无效或重复 " + key);
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T extends Module> void registerDataHandle(String key, RegisterDataHandle.Factory<T> factory) {
        checkOwner();
        String module = prefix(key);
        Objects.requireNonNull(factory);
        if (key.lastIndexOf(':') != module.length() || !catalog.types.containsKey(module))
            throw new IllegalArgumentException("无效的业务存储或签发键 " + key);
        if (catalog.handles.putIfAbsent(key, (storage, frame, request) ->
                factory.open((T) storage, frame, request)) != null)
            throw new IllegalArgumentException("句柄签发键重复 " + key);
    }

    @Override
    public DataHandle open(String key, DataObject request) {
        var view = BridgeFrames.current(this);
        checkAccess();
        var factory = catalog.handles.get(key);
        if (factory == null) throw new IllegalArgumentException("未知句柄键 " + key);
        var store = storage(true);
        var slot = slot(store, prefix(key));
        var instance = slot.get(store.cache, this::valid);
        var bound = storageBinding(store);
        var handle = view.issue(request, (frame, data) -> factory.open(instance, frame, data),
                () -> bound.getAsBoolean() && slot.loaded(instance));
        slot.track(handle, instance);
        return handle;
    }

    @Override
    public <T extends Module> void registerDataGetter(String key, DataGetter.Read<T, DataObject> method) {
        Objects.requireNonNull(method);
        this.<T>register(key, false, (s, a, d) -> CompletableFuture.completedFuture(method.read(s, a)));
    }

    /** 注册桥已经合并校验父子路径。此处仅绑定本地方法的接收者，远端请求桩不持有子项。 */
    public final synchronized void registerFileModule(String root, String child,
                                                      Supplier<Class<? extends Module>> type, List<String> paths) {
        registerFileModule(root, child, "", type, paths);
    }

    public final synchronized void registerFileModule(String root, String child, String parent,
                                                      Supplier<Class<? extends Module>> type, List<String> paths) {
        checkOwner();
        if (initialized) throw new IllegalStateException("文件子模块装配已结束");
        if (!catalog.files.sources.containsKey(root) || !catalog.files.diskRoots.containsKey(root)) {
            throw new IllegalArgumentException("未登记的文件根 " + root);
        }
        for (String path : paths) {
            if (!prefix(path).equals(root)) throw new IllegalArgumentException("路径不属于文件根 " + path);
        }
        catalog.files.children.computeIfAbsent(root, ignored -> new FileMethods()).register(child, parent, type, paths);
    }

    @Override
    public <T extends Module> void registerDataGetter(String key, DataGetter.Watch<T, DataObject> method) {
        Objects.requireNonNull(method);
        this.<T>register(key, true, (s, a, d) -> CompletableFuture.completedFuture(method.read(s, a, d)));
    }

    @Override
    public <T extends Module> void registerAsyncDataGetter(String key,
                                                         DataGetter.Read<T, CompletionStage<DataObject>> method) {
        Objects.requireNonNull(method);
        this.<T>register(key, false, (s, a, d) -> method.read(s, a));
    }

    @Override
    public <T extends Module> void registerAsyncDataGetter(String key,
                                                         DataGetter.Watch<T, CompletionStage<DataObject>> method) {
        register(key, true, Objects.requireNonNull(method));
    }

    @SuppressWarnings("unchecked") // 注册桥已核对声明类，调用时的实例按同一模块键取得。
    private <T extends Module> void register(String key, boolean watch,
                                           DataGetter.Watch<T, CompletionStage<DataObject>> method) {
        checkOwner();
        String moduleKey = prefix(key);
        if (catalog.entry(moduleKey) == null) throw new IllegalArgumentException("未登记的存储 " + moduleKey);
        put(moduleKey, new Getter(key, watch, (s, a, d) -> method.read((T) s, a, d), null));
    }

    /** 注册桥只提交声明和未绑定的处理函数，具体烘焙器跟随存储实例的生命周期。 */
    public final void registerFileProcessor(String key, boolean bake, boolean preload,
                                            boolean persistent, int version, String provider,
                                            BiFunction<Module, Snapshot, DataObject> method) {
        checkOwner();
        String module = prefix(key);
        if (!catalog.files.sources.containsKey(module)) throw new IllegalArgumentException("未登记的文件来源 " + module);
        var processor = new FileProcessor(key, bake, preload, persistent, version, provider, method);
        put(module, new Getter(key, true, null, processor));
    }

    private void put(String module, Getter getter) {
        var tree = catalog.trees.computeIfAbsent(module, ignored -> new PathTree<>());
        tree.register(getter.key.substring(module.length() + 1), getter,
                getter.processor != null && getter.processor.preload());
    }

    public final void registerProxy(String key, boolean watch) {
        checkOwner();
        put(prefix(key), new Getter(key, watch, null, null));
    }

    public final void exposeCommon(String key) {
        checkOwner();
        String module = prefix(key);
        var tree = catalog.trees.get(module);
        Getter getter = tree == null ? null : tree.declaration(key.substring(module.length() + 1));
        if (getter == null || getter.call == null) throw new IllegalArgumentException("缺少本地读取入口 " + key);
        catalog.common.add(key);
    }

    private PathTree.Match<Getter> match(String key) {
        String module = prefix(key);
        var tree = catalog.trees.get(module);
        return tree == null ? null : tree.find(key.substring(module.length() + 1));
    }

    public final boolean isCommon(String key) {
        var match = match(key);
        return match != null && catalog.common.contains(match.value().key);
    }

    public final boolean supportsWatch(String key) {
        var match = match(key);
        return match != null && match.value().watch;
    }

    @Override
    public boolean has(String key, Class<?> type, Class<?>... required) {
        checkAccess();
        checkKey(key);
        return matchesEntry(catalog.types, key, type, required);
    }

    final boolean matchesEntry(Map<String, Lazy<Class<? extends Module>>> entries, String key, Class<?> type, Class<?>... required) {
        checkKey(key);
        var registered = entries.get(key);
        Class<?> actual = entries == catalog.types && CommandSystemFiles.KEY.equals(key)
                ? catalog.files.implementationType() : registered == null ? null : registered.get();
        boolean matches = matches(actual, type);
        for (Class<?> other : required) matches &= matches(actual, other);
        return matches;
    }

    static boolean matches(Class<?> actual, Class<?> type) {
        if (!type.isInterface()) throw new IllegalArgumentException("查询类型必须为接口 " + type);
        return actual != null && type.isAssignableFrom(actual);
    }

    @Override
    public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) {
        if (!has(key, type, required)) return Optional.empty();
        if (CommandSystemFiles.KEY.equals(key)) return Optional.of(type.cast(files()));
        return load(key, type);
    }

    final <T> Optional<T> load(String key, Class<T> type) {
        Module instance;
        try {
            Storage store = storage(true);
            StorageSlot slot = slot(store, key);
            instance = slot.get(store.cache, this::valid);
            if (instance instanceof FileDatabase rooted) {
                var selected = selectedRoot(store, key);
                instance = rooted.bound(selected, this, slot.view(selected, () -> store.cache));
            }
        } catch (IllegalStateException failure) {
            throw new IllegalStateException("存储加载失败 " + key, failure);
        }
        checkAccess();
        return Optional.of(type.cast(instance));
    }

    final StorageSlot slot(Storage store, String key) {
        return store.slot(key, catalog.entry(key).get(), catalog);
    }

    @Override
    public CompletionStage<DataObject> read(String key, DataObject args) {
        return read(key, args, null);
    }

    @Override
    public CompletionStage<DataObject> read(String key, DataObject args, DirtyMarkTransfer dirty) {
        return read(key, args, dirty, false);
    }

    /** 跨端请求在分派时复核同一个命中项，不能从更具体的私有路径回退到公开模板。 */
    protected final CompletionStage<DataObject> read(String key, DataObject args, DirtyMarkTransfer dirty,
                                                      boolean commonOnly) {
        try {
            checkAccess();
            Objects.requireNonNull(args);
            var match = match(key);
            if (match == null) throw new IllegalArgumentException("未知读取键 " + key);
            Getter getter = match.value();
            if (commonOnly && !catalog.common.contains(getter.key)) throw new SecurityException("未公开的读取路径");
            if (dirty != null && !getter.watch) throw new UnsupportedOperationException("不支持监听 " + key);
            if (getter.processor != null) {
                if (!args.values().isEmpty()) throw new IllegalArgumentException("文件处理不接受额外参数 " + key);
                return files().process(key, dirty, getter);
            }
            // 请求桩保留原始参数，路径只在最终执行端绑定一次。putAll 拒绝覆盖同名业务字段。
            if (getter.call == null) return request(key, args, dirty);
            var parameters = match.parameters();
            DataObject bound = parameters.isEmpty() ? args : args.toBuilder().putAll(parameters).build();
            Storage store = storage(true);
            return slot(store, prefix(key)).read(key, bound, dirty, getter, store.cache, this::valid);
        } catch (RuntimeException failure) {
            return CompletableFuture.failedFuture(failure);
        }
    }

    protected CompletionStage<DataObject> request(String key, DataObject args, DirtyMarkTransfer dirty) {
        return CompletableFuture.failedFuture(new IllegalStateException("客户端请求桩尚未连接"));
    }

    @Override
    public CompletionStage<Snapshot> readFile(String key, DirtyMarkTransfer dirty) {
        return files().readFile(key, dirty);
    }

    @Override
    public <T> CompletionStage<T> bakeFile(String key, Cache.Baker<Snapshot, T> baker, DirtyMarkTransfer dirty) {
        return files().bakeFile(key, baker, dirty);
    }

    @Override
    public void unwatchFile(String key, DirtyMarkTransfer dirty) { files().unwatchFile(key, dirty); }

    @Override
    public boolean markCleanIfCurrent(DirtyMarkTransfer dirty) { return files().markCleanIfCurrent(dirty); }

    @Override
    public final synchronized void init(DataObject data) {
        checkOwner();
        Objects.requireNonNull(data);
        files().init(data);
        initStorages(data);
        initialized = true;
    }

    protected void initStorages(DataObject data) {
        local.init(data);
    }

    @Override
    public boolean release(String key) {
        checkKey(key);
        return catalog.types.containsKey(key) && releaseEntry(key);
    }

    final boolean releaseEntry(String key) {
        Storage existing = storage(false);
        return existing != null && existing.release(key);
    }

    @Override
    public void saveOnRelease() {
        Storage existing = storage(false);
        if (existing != null) existing.save();
    }

    @Override
    public synchronized void close() {
        if (!owner) throw new SecurityException("账号入口不能关闭主表");
        if (catalog.closed) return;
        catalog.closed = true;
        closeStorages();
    }

    protected void closeStorages() {
        local.close();
    }

    /** 客户端保存登记的句柄。服务端只在首次命中具体键时创建账号自己的句柄。 */
    protected static final class Storage {
        private final Map<String, StorageSlot> slots = new HashMap<>();
        final FileSubscriptions files = new FileSubscriptions();
        volatile CacheImpl cache;
        private final FileSystemModule.Registry declarations;
        private final Map<String, RootFiles> mounted = new ConcurrentHashMap<>();
        private volatile DataObject initial;

        private Storage(Path directory, FileSystemModule.Registry declarations) {
            this.declarations = declarations;
            cache = new CacheImpl(() -> declarations.persistence(directory));
        }

        /** 只为实际访问的文件根分配监听器。模块空闲释放不会撤销根上仍然有效的监听。 */
        RootFiles root(String key) {
            String folder = declarations.diskRoots.get(key);
            if (folder == null) return null;
            RootFiles current = mounted.get(key);
            if (current != null) return current;
            synchronized (mounted) {
                if (cache.isClosed()) throw new SecurityException("文件存储已关闭");
                return mounted.computeIfAbsent(key, name -> RootFiles.directory(cache, name, folder));
            }
        }

        private void resetCache(Path directory) {
            CacheImpl previous;
            var notifications = new HashMap<String, Runnable>();
            synchronized (this) {
                synchronized (mounted) {
                    previous = cache;
                    var next = new CacheImpl(() -> declarations.persistence(directory));
                    mounted.forEach((key, files) -> notifications.put(key, files.retire()));
                    mounted.clear();
                    cache = next;
                }
            }
            notifications.values().forEach(Runnable::run);
            notifications.keySet().forEach(this::retireChildren);
            snapshot().forEach(StorageSlot::closeHandles);
            previous.close();
        }

        private void retireChildren(String key) {
            StorageSlot slot = existing(key);
            if (slot != null) slot.rootChanged();
        }

        public void pollFileChanges() {
            mounted.values().forEach(RootFiles::poll);
        }

        private synchronized StorageSlot slot(String key, Class<? extends Module> type, Catalog catalog) {
            StorageSlot slot = slots.get(key);
            if (slot != null) return slot;
            var handle = new ModuleHandle<>(type);
            if (initial != null) handle.init(initial);
            var tree = catalog.trees.computeIfAbsent(key, ignored -> new PathTree<>());
            slot = new StorageSlot(key, handle, files, tree, () -> initial, () -> root(key), catalog.files.children.get(key));
            slots.put(key, slot);
            return slot;
        }

        private synchronized StorageSlot existing(String key) {
            return slots.get(key);
        }

        private synchronized List<StorageSlot> snapshot() {
            return List.copyOf(slots.values());
        }

        public synchronized void init(DataObject data) {
            Objects.requireNonNull(data);
            for (StorageSlot slot : snapshot()) slot.init(data);
            initial = data;
        }

        private boolean release(String key) {
            StorageSlot slot = existing(key);
            return slot != null && slot.release();
        }

        public void save() {
            snapshot().forEach(StorageSlot::save);
        }

        public void removeExpiredWatches() {
            files.removeExpired();
        }

        public void close() {
            cache.close();
            List<RootFiles> roots;
            synchronized (mounted) {
                roots = List.copyOf(mounted.values());
                mounted.clear();
            }
            roots.forEach(RootFiles::close);
            try {
                files.removeExpired();
            } finally {
                snapshot().forEach(StorageSlot::close);
            }
        }
    }
}

package org.blackhuhu.commandsystem.database;

import net.neoforged.neoforge.common.util.Lazy;
import org.blackhuhu.commandsystem.api.AutoRegistry;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.bridge.DataHandle;
import org.blackhuhu.commandsystem.api.database.bridge.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.database.identity.DatabaseIdentity;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.database.bridge.BridgeTransaction;
import org.blackhuhu.commandsystem.database.cache.CacheImpl;
import org.blackhuhu.commandsystem.database.identity.DatabaseIdentityImpl;
import org.blackhuhu.commandsystem.database.path.PathTree;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** 本端只登记一份类型和未绑定的读取函数。每个实际存储范围独立持有已访问的句柄。 */
public class DatabaseRegistryImpl implements DatabaseRegistry.WithHandles, AutoCloseable {
    private record Getter(String key, boolean watch, DataGetter.Watch<Module, CompletionStage<DataObject>> call) {}

    private record StorageType(Lazy<Class<? extends Module>> type, Lazy<List<Method>> bakes) {}

    private static final class Catalog {
        final Map<String, StorageType> types = new ConcurrentHashMap<>();
        final Map<String, RegisterDataHandle.Factory<Module>> handles = new ConcurrentHashMap<>();
        final Map<String, PathTree<Getter>> trees = new ConcurrentHashMap<>();
        final Set<String> common = ConcurrentHashMap.newKeySet();
        volatile boolean closed;
    }

    protected final DataObjectCodec objects;
    private final Catalog catalog;
    private final boolean owner;
    private final Storage local;
    private volatile Cache boundCache;

    public DatabaseRegistryImpl() {
        this(false, defaultCodec());
    }

    protected static DataObjectCodec defaultCodec() {
        return AutoRegistry.isReady() ? DataObjectTypeRegister.createDataObjects() : Standalone.CODEC;
    }

    // 独立工具没有 FML 自动扫描阶段。
    private static final class Standalone {
        static final DataObjectCodec CODEC = DataObjectTypeRegister.builtins().create();
    }

    /** 服务端主表只记录声明，客户端按需创建各自的存储句柄。 */
    protected DatabaseRegistryImpl(boolean server, DataObjectCodec objects) {
        this.objects = Objects.requireNonNull(objects);
        catalog = new Catalog();
        owner = true;
        local = server ? null : newStorage();
    }

    /** 账号访问入口只共享声明，不能修改主表。 */
    protected DatabaseRegistryImpl(DatabaseRegistryImpl master) {
        objects = master.objects;
        catalog = master.catalog;
        owner = false;
        local = null;
    }

    protected boolean valid() {
        return !catalog.closed;
    }

    /** 私有注册表对象是签发依据，不对存储方法或业务参数开放。 */
    protected final DatabaseIdentityImpl issueIdentity(Object session, Side side, UUID player, UUID account,
                                                        BooleanSupplier live) {
        return new DatabaseIdentityImpl(catalog, session, side, player, account, live);
    }

    protected DatabaseIdentityImpl bindingIdentity() {
        return localIdentity(null, null);
    }

    protected final DatabaseIdentityImpl localIdentity(UUID player, UUID account) {
        if (local == null) throw new SecurityException("缺少玩家绑定");
        var session = local.cache;
        return issueIdentity(session, Side.CLIENT, player, account,
                () -> valid() && local.cache == session && !session.isClosed());
    }

    @Override public final DatabaseIdentityImpl identity() {
        if (catalog.closed) throw new IllegalStateException("数据库已关闭");
        checkAccess();
        return BridgeTransaction.identityFor(bindingIdentity());
    }

    protected final Storage newStorage() {
        return new Storage();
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

    protected final void resetLocalCache() {
        checkOwner();
        local.resetCache();
    }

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
    public void registerDatabaseMethod(String key, Supplier<Class<? extends Module>> type) {
        registerDatabaseMethod(key, type, null);
    }

    /** 自动注册将第二阶段的烘焙清单和所属存储一起装配，最后发布存储键。 */
    public synchronized void registerDatabaseMethod(String key, Supplier<Class<? extends Module>> type,
                                                     BakeRegistry bakes) {
        checkOwner();
        checkKey(key);
        if (key.indexOf(':') >= 0) throw new IllegalArgumentException("存储键不能含冒号 " + key);
        Objects.requireNonNull(type);
        if (catalog.types.containsKey(key)) throw new IllegalArgumentException("存储键重复 " + key);
        Lazy<Class<? extends Module>> resolved = Lazy.of(type::get);
        var methods = Lazy.of(() -> bakes == null ? BakeRegistry.manual(resolved.get()) : bakes.resolve(key, resolved.get()));
        catalog.types.put(key, new StorageType(resolved, methods));
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T extends Module> void registerDataHandle(String key, RegisterDataHandle.Factory<T> factory) {
        checkOwner();
        String module = prefix(key);
        Objects.requireNonNull(factory);
        if (key.lastIndexOf(':') != module.length() || !catalog.types.containsKey(module))
            throw new IllegalArgumentException("无效的业务存储或签发键 " + key);
        if (catalog.handles.putIfAbsent(key, (storage, identity, request, builder) ->
                factory.open((T) storage, identity, request, builder)) != null)
            throw new IllegalArgumentException("句柄签发键重复 " + key);
    }

    @Override
    public final DataHandle open(DatabaseIdentity identity, String key, DataObject request) {
        var current = identity();
        if (!(identity instanceof DatabaseIdentityImpl card) || !card.sameBinding(current))
            throw new SecurityException("身份证不属于当前数据库绑定");
        return BridgeTransaction.access(card, view -> openHandle(view, key, request));
    }

    private DataHandle openHandle(BridgeTransaction view, String key, DataObject request) {
        checkKey(key);
        var factory = catalog.handles.get(key);
        if (factory == null) throw new IllegalArgumentException("未知句柄键 " + key);
        var store = storage(true);
        var slot = slot(store, prefix(key));
        var instance = slot.get(store.cache, this::valid);
        var bound = storageBinding(store);
        var handle = view.issue(request, instance, factory, objects,
                () -> bound.getAsBoolean() && slot.loaded(instance));
        slot.track(handle, instance);
        return handle;
    }

    @Override
    public <T extends Module> void registerDataGetter(String key, DataGetter.Read<T, DataObject> method) {
        Objects.requireNonNull(method);
        this.<T>register(key, false, (s, a, d) -> CompletableFuture.completedFuture(method.read(s, a)));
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
        if (!catalog.types.containsKey(moduleKey)) throw new IllegalArgumentException("未登记的存储 " + moduleKey);
        put(moduleKey, new Getter(key, watch, (s, a, d) -> method.read((T) s, a, d)));
    }

    private void put(String module, Getter getter) {
        var tree = catalog.trees.computeIfAbsent(module, ignored -> new PathTree<>());
        tree.register(getter.key.substring(module.length() + 1), getter);
    }

    public final void registerProxy(String key, boolean watch) {
        checkOwner();
        put(prefix(key), new Getter(key, watch, null));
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
        var registered = catalog.types.get(key);
        Class<?> actual = registered == null ? null : registered.type.get();
        boolean matches = matches(actual, type);
        for (Class<?> other : required) matches &= matches(actual, other);
        return matches;
    }

    private static boolean matches(Class<?> actual, Class<?> type) {
        if (!type.isInterface()) throw new IllegalArgumentException("查询类型必须为接口 " + type);
        return actual != null && type.isAssignableFrom(actual);
    }

    @Override
    public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) {
        if (!has(key, type, required)) return Optional.empty();
        Module instance;
        try {
            Storage store = storage(true);
            StorageSlot slot = slot(store, key);
            instance = slot.get(store.cache, this::valid);
        } catch (IllegalStateException failure) {
            throw new IllegalStateException("存储加载失败 " + key, failure);
        }
        checkAccess();
        return Optional.of(type.cast(instance));
    }

    private StorageSlot slot(Storage store, String key) {
        return store.slot(key, catalog.types.get(key));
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
            // 请求桩保留原始参数，路径只在最终执行端绑定一次。拒绝覆盖同名业务字段。
            if (getter.call == null) return request(key, args, dirty);
            var parameters = match.parameters();
            DataObject bound = args;
            if (!parameters.isEmpty()) {
                var fields = new LinkedHashMap<String, Object>(args.values());
                parameters.forEach((name, value) -> {
                    if (fields.putIfAbsent(name, value) != null)
                        throw new IllegalArgumentException("路径参数与业务字段重名 " + name);
                });
                bound = objects.fromMap(fields);
            }
            Storage store = storage(true);
            return slot(store, prefix(key)).read(key, bound, dirty, getter.call, store.cache, this::valid);
        } catch (RuntimeException failure) {
            return CompletableFuture.failedFuture(failure);
        }
    }

    protected CompletionStage<DataObject> request(String key, DataObject args, DirtyMarkTransfer dirty) {
        return CompletableFuture.failedFuture(new IllegalStateException("客户端请求桩尚未连接"));
    }

    @Override
    public final synchronized void init(DataObject data) {
        checkOwner();
        Objects.requireNonNull(data);
        initStorages(data);
    }

    protected void initStorages(DataObject data) {
        local.init(data);
    }

    @Override
    public boolean release(String key) {
        checkKey(key);
        if (!catalog.types.containsKey(key)) return false;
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
        private volatile CacheImpl cache = new CacheImpl();
        private DataObject initial;

        private void resetCache() {
            CacheImpl previous;
            synchronized (this) {
                previous = cache;
                cache = new CacheImpl();
            }
            snapshot().forEach(StorageSlot::closeHandles);
            previous.close();
        }

        private synchronized StorageSlot slot(String key, StorageType declaration) {
            StorageSlot slot = slots.get(key);
            if (slot != null) return slot;
            var handle = new ModuleHandle<>(declaration.type.get());
            if (initial != null) handle.init(initial);
            slot = new StorageSlot(key, handle, declaration.bakes::get);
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

        public void close() {
            cache.close();
            snapshot().forEach(StorageSlot::close);
        }
    }
}

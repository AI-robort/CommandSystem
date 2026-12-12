package org.blackhuhu.commandsystem.subsystem.database;

import net.neoforged.neoforge.common.util.Lazy;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.subsystem.database.cache.CacheImpl;
import org.blackhuhu.commandsystem.subsystem.database.construction.ConstructionClient;
import org.blackhuhu.commandsystem.subsystem.database.construction.ConstructionViewImpl;
import org.blackhuhu.commandsystem.subsystem.database.file_web.FileWebImpl;
import org.blackhuhu.commandsystem.subsystem.database.file_web.FileWebRuntime;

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
import java.util.regex.Pattern;

/** 本端只登记一份类型和未绑定的读取函数。每个实际存储范围独立持有已访问的句柄。 */
public class DatabaseRegistryImpl implements DatabaseRegistry, AutoCloseable {
    private record Getter(String module, boolean watch, DataGetter.Watch<Module, CompletionStage<DataObject>> call,
                          FileProcessor processor) {}

    /** 文件获取方法属于本地类型声明，不进入业务读取表和跨端代理表。 */
    private record Registration(Class<? extends Module> type, FileGetter<?> file) {
        @SuppressWarnings("unchecked") // 先确认存储同时实现 Module 和 FileSource，再绑定交叉类型。
        static <T extends Module & FileSource> Registration resolve(Class<? extends Module> type) {
            FileGetter<?> getter = FileSource.class.isAssignableFrom(type)
                    ? new FileGetter<>((Class<T>) type, FileSource::readFile) : null;
            return new Registration(type, getter);
        }
    }

    private record FileGetter<T extends Module & FileSource>(Class<T> type, DataGetter.File<T> method) {
        CompletionStage<Snapshot> read(Module instance, String path, DirtyMarkTransfer dirty) {
            return method.read(type.cast(instance), path, dirty);
        }
    }

    @FunctionalInterface
    private interface FileOperation<R> {
        CompletionStage<R> apply(StorageSlot slot, FileGetter<?> getter, Module instance, String path);
    }

    private static final class Catalog {
        final Map<String, Lazy<Registration>> types = new ConcurrentHashMap<>();
        final Map<String, Getter> getters = new ConcurrentHashMap<>();
        final Set<String> common = ConcurrentHashMap.newKeySet();
        volatile FileWebRuntime fileWeb;
        volatile ConstructionClient construction;
        volatile boolean closed;
    }

    private final Catalog catalog;
    private final boolean owner;
    private final Storage local;
    private volatile Cache boundCache;

    public DatabaseRegistryImpl() {
        this(false);
    }

    /** 服务端主表只记录声明，客户端按需创建各自的存储句柄。 */
    protected DatabaseRegistryImpl(boolean server) {
        catalog = new Catalog();
        owner = true;
        local = server ? null : new Storage(DatabasePaths.localCache());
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

    /** 由宿主为主表装配一次。各账号仍按原流程懒加载自己的入口。 */
    public final synchronized void attachFileWeb(FileWebRuntime runtime) {
        checkOwner();
        if (catalog.fileWeb != null) throw new IllegalStateException("文件网已装配");
        catalog.fileWeb = Objects.requireNonNull(runtime);
    }

    public final synchronized void attachConstruction(ConstructionClient client) {
        checkOwner();
        if (local == null || catalog.construction != null) throw new IllegalStateException("施工视图仅在客户端装配一次");
        catalog.construction = Objects.requireNonNull(client);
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
        CacheImpl previous = local.cache;
        local.cache = new CacheImpl(directory);
        previous.close();
        local.removeExpiredWatches();
    }

    /** 文件网视图持有本次访问的有效性检查，不能在换号后重新取得新绑定。 */
    public final BooleanSupplier fileBinding() {
        return fileBinding(storage(true));
    }

    private BooleanSupplier fileBinding(Storage store) {
        CacheImpl cache = store.cache;
        return () -> valid() && store.cache == cache && !cache.isClosed();
    }

    /** 同一绑定下的账号入口共用身份；绑定过期后不再使用旧身份。 */
    public final Object fileScope() {
        Storage store = storage(true);
        return store.fileScope(fileBinding(store));
    }

    /** 文件网内部使用。单个文件交付成功不能代替整组图发布。 */
    public interface FileGraph {
        boolean current();
        boolean published();
    }

    public final FileGraph beginFileGraph(DirtyMarkTransfer dirty) {
        Objects.requireNonNull(dirty);
        Storage store = storage(true);
        return store.files.beginGraph(dirty, fileBinding(store));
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

    private static String prefix(String key) {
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
        if (catalog.types.putIfAbsent(key, Lazy.of(() -> Registration.resolve(type.get()))) != null) {
            throw new IllegalArgumentException("存储键重复 " + key);
        }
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
        put(key, new Getter(moduleKey, watch, (s, a, d) -> method.read((T) s, a, d), null));
    }

    /** 注册桥只提交声明和未绑定的处理函数，具体烘焙器跟随存储实例的生命周期。 */
    public final void registerFileProcessor(String key, Pattern pattern, boolean bake, boolean preload,
                                            boolean persistent, int version, String provider,
                                            BiFunction<Module, Snapshot, DataObject> method) {
        checkOwner();
        String module = prefix(key);
        if (!catalog.types.containsKey(module)) throw new IllegalArgumentException("未登记的文件来源 " + module);
        var processor = new FileProcessor(key, pattern, bake, preload, persistent, version, provider, method);
        put(key, new Getter(module, true, null, processor));
    }

    private void put(String key, Getter getter) {
        checkKey(key);
        if (catalog.getters.putIfAbsent(key, getter) != null) throw new IllegalArgumentException("读取键重复 " + key);
    }

    public final void registerProxy(String key, boolean watch) {
        checkOwner();
        prefix(key);
        put(key, new Getter(null, watch, null, null));
    }

    public final void exposeCommon(String key) {
        checkOwner();
        Getter getter = catalog.getters.get(key);
        if (getter == null || getter.call == null) throw new IllegalArgumentException("缺少本地读取入口 " + key);
        catalog.common.add(key);
    }

    public final boolean isCommon(String key) {
        return catalog.common.contains(key);
    }

    public final boolean supportsWatch(String key) {
        Getter getter = catalog.getters.get(key);
        return getter != null && getter.watch;
    }

    @Override
    public boolean has(String key, Class<?> type, Class<?>... required) {
        checkAccess();
        checkKey(key);
        var registered = catalog.types.get(key);
        Class<?> actual = registered == null ? null : registered.get().type;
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
            instance = slot(store, key).get(store.cache, this::valid);
            if (instance instanceof FileWebImpl files) {
                store.fileWeb = catalog.fileWeb;
                instance = files.bound(store.fileWeb, this);
            }
            if (instance instanceof ConstructionViewImpl view) view.bind(catalog.construction);
        } catch (IllegalStateException failure) {
            throw new IllegalStateException("存储加载失败 " + key, failure);
        }
        checkAccess();
        return Optional.of(type.cast(instance));
    }

    private StorageSlot slot(Storage store, String key) {
        return store.slot(key, catalog.types.get(key).get().type, catalog);
    }

    @Override
    public CompletionStage<DataObject> read(String key, DataObject args) {
        return read(key, args, null);
    }

    @Override
    public CompletionStage<DataObject> read(String key, DataObject args, DirtyMarkTransfer dirty) {
        try {
            checkAccess();
            prefix(key);
            Objects.requireNonNull(args);
            Getter getter = catalog.getters.get(key);
            if (getter == null) throw new IllegalArgumentException("未知读取键 " + key);
            if (dirty != null && !getter.watch) throw new UnsupportedOperationException("不支持监听 " + key);
            if (getter.processor != null) {
                FileProcessor processor = getter.processor;
                String path = processor.path(args);
                // 走文件交付流程，命中成品也要传递本次原标记，处理失败不能确认原文已交付。
                String fileKey = getter.module + ":" + path;
                if (!processor.bake()) {
                    return file(fileKey, key, dirty, (slot, source, instance, internal) ->
                            source.read(instance, internal, dirty), processor::process);
                }
                return file(fileKey, key, dirty, (slot, source, instance, internal) ->
                        ((FileSource) instance).bakeFile(internal, slot.baker(processor), dirty));
            }
            if (getter.call == null) return request(key, args, dirty);
            Storage store = storage(true);
            return slot(store, getter.module).read(key, args, dirty, getter.call, store.cache, this::valid);
        } catch (RuntimeException failure) {
            return CompletableFuture.failedFuture(failure);
        }
    }

    protected CompletionStage<DataObject> request(String key, DataObject args, DirtyMarkTransfer dirty) {
        return CompletableFuture.failedFuture(new IllegalStateException("客户端请求桩尚未连接"));
    }

    @Override
    public CompletionStage<Snapshot> readFile(String key, DirtyMarkTransfer dirty) {
        return file(key, null, dirty, (slot, getter, instance, internal) -> getter.read(instance, internal, dirty));
    }

    @Override
    public <T> CompletionStage<T> bakeFile(String key, Cache.Baker<Snapshot, T> baker, DirtyMarkTransfer dirty) {
        if (baker == null) return CompletableFuture.failedFuture(new NullPointerException("烘焙器不能为空"));
        return file(key, null, dirty, (slot, getter, instance, internal) ->
                getter.type.cast(instance).bakeFile(internal, baker, dirty));
    }

    private <T> CompletionStage<T> file(String key, String processor, DirtyMarkTransfer dirty, FileOperation<T> operation) {
        return file(key, processor, dirty, operation, (instance, value) -> value);
    }

    private <S, T> CompletionStage<T> file(String key, String processor, DirtyMarkTransfer dirty,
                                            FileOperation<S> operation, BiFunction<Module, S, T> convert) {
        try {
            checkAccess();
            String module = prefix(key);
            var registered = catalog.types.get(module);
            FileGetter<?> getter = registered == null ? null : registered.get().file;
            if (getter == null) throw new IllegalArgumentException("未知文件来源 " + module);
            String internal = key.substring(module.length() + 1);
            Storage store = storage(true);
            CacheImpl cache = store.cache;
            BooleanSupplier current = () -> valid() && store.cache == cache && !cache.isClosed();
            // 取消外层等待不能中断共享加载或提前释放句柄，也不能记成一次成功交付。
            var delivery = new CompletableFuture<T>();
            StorageSlot slot = store.slot(module, getter.type, catalog);
            slot.invoke(cache, current, instance ->
                    store.files.read(key, processor, dirty, current, (FileSource) instance, delivery::isCancelled,
                            () -> operation.apply(slot, getter, instance, internal), input -> convert.apply(instance, input)))
                    .whenComplete((value, failure) -> {
                        if (failure == null) delivery.complete(value);
                        else delivery.completeExceptionally(failure);
                    });
            return delivery;
        } catch (RuntimeException failure) {
            return CompletableFuture.failedFuture(failure);
        }
    }

    @Override
    public void unwatchFile(String key, DirtyMarkTransfer dirty) {
        prefix(key);
        Storage store = storage(false);
        if (store != null && dirty != null) store.files.unwatch(key, dirty);
    }

    @Override
    public boolean markCleanIfCurrent(DirtyMarkTransfer dirty) {
        Objects.requireNonNull(dirty);
        Storage store = storage(false);
        return store != null && store.files.confirm(dirty);
    }

    @Override
    public final synchronized void init(DataObject data) {
        checkOwner();
        Objects.requireNonNull(data);
        DatabasePaths.initialize();
        initStorages(data);
    }

    protected void initStorages(DataObject data) {
        local.init(data);
    }

    @Override
    public boolean release(String key) {
        checkKey(key);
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
        try {
            closeStorages();
        } finally {
            try {
                if (catalog.construction != null) catalog.construction.reset();
            } finally {
                if (catalog.fileWeb != null) catalog.fileWeb.close();
            }
        }
    }

    /** 先让本端存储完成保存和释放，最后再关闭它们共用的文件网。 */
    protected void closeStorages() {
        local.close();
    }

    /** 客户端保存登记的句柄。服务端只在首次命中具体键时创建账号自己的句柄。 */
    protected static final class Storage {
        private final Map<String, StorageSlot> slots = new HashMap<>();
        private final FileSubscriptions files = new FileSubscriptions();
        private volatile CacheImpl cache;
        private volatile FileWebRuntime fileWeb;
        private Object scope;
        private BooleanSupplier scopeValid;
        private volatile DataObject initial;

        public Storage(Path directory) {
            cache = new CacheImpl(directory);
        }

        private synchronized Object fileScope(BooleanSupplier valid) {
            if (!valid.getAsBoolean()) throw new SecurityException("文件访问绑定已过期");
            if (scope == null || !scopeValid.getAsBoolean()) {
                scope = new Object();
                scopeValid = valid;
            }
            return scope;
        }

        private synchronized StorageSlot slot(String key, Class<? extends Module> type, Catalog catalog) {
            StorageSlot slot = slots.get(key);
            if (slot != null) return slot;
            var handle = new ModuleHandle<>(type);
            if (initial != null) handle.init(initial);
            List<FileProcessor> processors = catalog.getters.values().stream()
                    .filter(g -> key.equals(g.module) && g.processor != null && g.processor.bake())
                    .map(Getter::processor).toList();
            slot = new StorageSlot(key, handle, files, processors, () -> initial);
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
            for (StorageSlot slot : snapshot()) slot.handle.init(data);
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
            FileWebRuntime web = fileWeb;
            if (web != null) web.removeExpired();
        }

        public void close() {
            cache.close();
            try {
                files.removeExpired();
            } finally {
                snapshot().forEach(StorageSlot::close);
            }
        }
    }
}

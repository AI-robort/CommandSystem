package org.blackhuhu.commandsystem.subsystem.database;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.subsystem.database.construction.ConstructionClient;
import org.blackhuhu.commandsystem.subsystem.database.construction.ConstructionViewImpl;
import org.blackhuhu.commandsystem.subsystem.database.file_web.FileWebImpl;
import org.blackhuhu.commandsystem.subsystem.database.file_web.FileWebRuntime;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;

/** 本端只登记一份类型和未绑定的读取函数。每个实际存储范围独立持有已访问的句柄。 */
public class DatabaseRegistryImpl implements DatabaseRegistry, AutoCloseable {
    private record Getter(String module, boolean watch, DataGetter.Watch<Module, CompletionStage<DataObject>> call) {}

    private static final class Catalog {
        final Map<String, Class<? extends Module>> types = new ConcurrentHashMap<>();
        final Map<String, Getter> getters = new ConcurrentHashMap<>();
        final Set<String> common = ConcurrentHashMap.newKeySet();
        volatile FileWebRuntime fileWeb;
        volatile ConstructionClient construction;
        volatile boolean closed;
    }

    private final Catalog catalog;
    private final boolean owner;
    private final Storage local;

    public DatabaseRegistryImpl() {
        this(false);
    }

    /** 服务端主表只记录声明，不能把注册桥传入的句柄当作某个账号的句柄。 */
    protected DatabaseRegistryImpl(boolean server) {
        catalog = new Catalog();
        owner = true;
        local = server ? null : new Storage();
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

    private static void checkKey(String key) {
        if (key.isBlank()) throw new IllegalArgumentException("数据库键不能为空");
    }

    @Override
    public synchronized void registerDatabaseMethod(String key, ModuleHandle<?> handle) {
        checkOwner();
        checkKey(key);
        Objects.requireNonNull(handle);
        if (catalog.types.containsKey(key)) throw new IllegalArgumentException("存储键重复 " + key);
        if (local != null) local.register(key, handle);
        catalog.types.put(key, handle.type());
    }

    @Override
    public <T extends Module> void registerDataGetter(String key, String moduleKey, DataGetter.Read<T, DataObject> method) {
        Objects.requireNonNull(method);
        this.<T>register(key, moduleKey, false, (s, a, d) -> CompletableFuture.completedFuture(method.read(s, a)));
    }

    @Override
    public <T extends Module> void registerDataGetter(String key, String moduleKey, DataGetter.Watch<T, DataObject> method) {
        Objects.requireNonNull(method);
        this.<T>register(key, moduleKey, true, (s, a, d) -> CompletableFuture.completedFuture(method.read(s, a, d)));
    }

    @Override
    public <T extends Module> void registerAsyncDataGetter(String key, String moduleKey,
                                                         DataGetter.Read<T, CompletionStage<DataObject>> method) {
        Objects.requireNonNull(method);
        this.<T>register(key, moduleKey, false, (s, a, d) -> method.read(s, a));
    }

    @Override
    public <T extends Module> void registerAsyncDataGetter(String key, String moduleKey,
                                                         DataGetter.Watch<T, CompletionStage<DataObject>> method) {
        register(key, moduleKey, true, Objects.requireNonNull(method));
    }

    @SuppressWarnings("unchecked") // 注册桥已核对声明类，调用时的实例按同一模块键取得。
    private <T extends Module> void register(String key, String moduleKey, boolean watch,
                                           DataGetter.Watch<T, CompletionStage<DataObject>> method) {
        checkOwner();
        checkKey(moduleKey);
        if (!catalog.types.containsKey(moduleKey)) throw new IllegalArgumentException("未登记的存储 " + moduleKey);
        put(key, new Getter(moduleKey, watch, (s, a, d) -> method.read((T) s, a, d)));
    }

    private void put(String key, Getter getter) {
        checkKey(key);
        if (catalog.getters.putIfAbsent(key, getter) != null) throw new IllegalArgumentException("读取键重复 " + key);
    }

    public final void registerProxy(String key, boolean watch) {
        checkOwner();
        put(key, new Getter(null, watch, null));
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
        Class<?> actual = catalog.types.get(key);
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
            instance = slot(key).get();
            if (instance instanceof FileWebImpl files) files.bind(catalog.fileWeb);
            if (instance instanceof ConstructionViewImpl view) view.bind(catalog.construction);
        } catch (IllegalStateException failure) {
            throw new IllegalStateException("存储加载失败 " + key, failure);
        }
        checkAccess();
        return Optional.of(type.cast(instance));
    }

    private StorageSlot slot(String key) {
        return storage(true).slot(key, catalog.types.get(key));
    }

    @Override
    public CompletionStage<DataObject> read(String key, DataObject args) {
        return read(key, args, null);
    }

    @Override
    public CompletionStage<DataObject> read(String key, DataObject args, DirtyMarkTransfer dirty) {
        try {
            checkAccess();
            checkKey(key);
            Objects.requireNonNull(args);
            Getter getter = catalog.getters.get(key);
            if (getter == null) throw new IllegalArgumentException("未知读取键 " + key);
            if (dirty != null && !getter.watch) throw new UnsupportedOperationException("不支持监听 " + key);
            if (getter.call == null) return request(key, args, dirty);
            return slot(getter.module).read(key, args, dirty, getter.call, this::valid);
        } catch (RuntimeException failure) {
            return CompletableFuture.failedFuture(failure);
        }
    }

    protected CompletionStage<DataObject> request(String key, DataObject args, DirtyMarkTransfer dirty) {
        return CompletableFuture.failedFuture(new IllegalStateException("客户端请求桩尚未连接"));
    }

    @Override
    public void init(DataObject data) {
        checkOwner();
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
        private DataObject initial;

        public Storage() {}

        private synchronized StorageSlot register(String key, ModuleHandle<?> handle) {
            if (initial != null) handle.init(initial);
            var slot = new StorageSlot(handle);
            slots.put(key, slot);
            return slot;
        }

        private synchronized StorageSlot slot(String key, Class<? extends Module> type) {
            StorageSlot slot = slots.get(key);
            return slot != null ? slot : register(key, new ModuleHandle<>(type));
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
            StorageSlot slot;
            synchronized (this) {
                slot = slots.get(key);
            }
            return slot != null && slot.release();
        }

        public void save() {
            snapshot().forEach(StorageSlot::save);
        }

        public void close() {
            snapshot().forEach(StorageSlot::close);
        }
    }
}

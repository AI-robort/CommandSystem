package org.blackhuhu.commandsystem.subsystem.database;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.lua.LuaKernel;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.file_web.FileWeb;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaCodeLibrary;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.subsystem.database.cache.ResourceCacheImpl;
import org.blackhuhu.commandsystem.subsystem.database.cache.ResourceCacheRuntime;
import org.blackhuhu.commandsystem.subsystem.database.command_system.CommandSystemDataImpl;
import org.blackhuhu.commandsystem.subsystem.database.command_system.CommandSystemRuntime;
import org.blackhuhu.commandsystem.subsystem.database.construction.ConstructionClient;
import org.blackhuhu.commandsystem.subsystem.database.construction.ConstructionViewImpl;
import org.blackhuhu.commandsystem.subsystem.database.control_pack.ControlPackDataImpl;
import org.blackhuhu.commandsystem.subsystem.database.control_pack.ControlPackRuntime;
import org.blackhuhu.commandsystem.subsystem.database.file_web.FileWebImpl;
import org.blackhuhu.commandsystem.subsystem.database.file_web.FileWebRuntime;
import org.blackhuhu.commandsystem.subsystem.database.lua_code_library.LuaCodeLibraryImpl;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/** 本端只登记一份类型和未绑定的读取函数。每个实际存储范围独立持有已访问的句柄。 */
public class DatabaseRegistryImpl implements DatabaseRegistry, AutoCloseable {
    private record Getter(String module, boolean watch, DataGetter.Watch<Module, CompletionStage<DataObject>> call) {}
    private record LuaRuntime(LuaKernel kernel, DataObjectCodec objects) {}

    private static final class Catalog {
        final Map<String, Class<? extends Module>> types = new ConcurrentHashMap<>();
        final Map<String, Getter> getters = new ConcurrentHashMap<>();
        final Set<String> common = ConcurrentHashMap.newKeySet();
        volatile FileWebRuntime fileWeb;
        volatile ResourceCacheRuntime cache;
        volatile CommandSystemRuntime data;
        volatile ControlPackRuntime packs;
        volatile ConstructionClient construction;
        volatile LuaRuntime lua;
        volatile boolean closed;
    }

    private final Catalog catalog;
    private final boolean owner;
    private final Storage local;
    private ControlPackDataImpl packAccess;
    private ResourceCacheImpl cacheAccess;
    private CommandSystemDataImpl dataAccess;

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

    public final synchronized void attachResourceCache(ResourceCacheRuntime runtime) {
        checkOwner();
        if (catalog.cache != null) throw new IllegalStateException("资源缓存已装配");
        runtime.attach();
        catalog.cache = runtime;
    }

    public final synchronized void attachControlPacks(ControlPackRuntime runtime) {
        checkOwner();
        if (catalog.packs != null) throw new IllegalStateException("控制包已装配");
        catalog.packs = Objects.requireNonNull(runtime);
    }

    public final synchronized void attachCommandSystem(CommandSystemRuntime runtime) {
        checkOwner();
        if (catalog.data != null) throw new IllegalStateException("通用数据读取已装配");
        catalog.data = Objects.requireNonNull(runtime);
    }

    public final synchronized void attachConstruction(ConstructionClient client) {
        checkOwner();
        if (local == null || catalog.construction != null) throw new IllegalStateException("施工视图仅在客户端装配一次");
        catalog.construction = Objects.requireNonNull(client);
    }

    protected DatabaseProtocol.PackSelection packSelection() {
        throw new SecurityException("当前数据库未绑定账号");
    }

    private synchronized ControlPackDataImpl scoped(ControlPackDataImpl module) {
        return packAccess = module.scoped(packAccess, catalog.packs, this::packSelection);
    }

    protected UUID cachePlayer() { return null; }

    private synchronized ResourceCacheImpl scoped(ResourceCacheImpl module) {
        return cacheAccess = module.scoped(cacheAccess, catalog.cache, this::valid, cachePlayer());
    }

    private synchronized CommandSystemDataImpl scoped(CommandSystemDataImpl module) {
        return dataAccess = module.scoped(dataAccess, catalog.data, this, cachePlayer(), this::valid, this::packSelection);
    }

    /** 只装配本端共享的后端。此时不创建账号存储、代码库或脚本。 */
    public final synchronized void attachLua(LuaKernel kernel, DataObjectCodec objects) {
        checkOwner();
        if (catalog.lua != null) throw new IllegalStateException("Lua 后端已装配");
        catalog.lua = new LuaRuntime(Objects.requireNonNull(kernel), Objects.requireNonNull(objects));
    }

    protected void bindLua(LuaCodeLibraryImpl library, LuaKernel kernel, FileWeb files, DataObjectCodec objects) {
        library.bind(kernel, this, files, objects, () -> {});
    }

    /** 只保存当前存储中已加载的库。未加载或已空闲释放时返回 null。 */
    public final LuaCodeLibrary.Snapshot luaSnapshot() {
        Storage existing = storage(false);
        return existing == null ? null : existing.luaSnapshot();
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
            var slot = slot(key);
            var bind = luaBinder(slot);
            instance = bind == null ? slot.get() : slot.getLua(bind);
            if (instance instanceof FileWebImpl files) files.bind(catalog.fileWeb);
            if (instance instanceof ControlPackDataImpl packs) instance = scoped(packs);
            if (instance instanceof ResourceCacheImpl cache) instance = scoped(cache);
            if (instance instanceof CommandSystemDataImpl data) instance = scoped(data);
            if (instance instanceof ConstructionViewImpl view) view.bind(catalog.construction);
        } catch (IllegalStateException failure) {
            throw new IllegalStateException("存储加载失败 " + key, failure);
        }
        checkAccess();
        return Optional.of(type.cast(instance));
    }

    private Consumer<LuaCodeLibraryImpl> luaBinder(StorageSlot slot) {
        if (slot.handle.type() != LuaCodeLibraryImpl.class) return null;
        LuaRuntime lua = catalog.lua;
        if (lua == null) throw new IllegalStateException("数据库尚未装配 Lua 后端");
        // 在取得代码库句柄锁之前解析依赖，避免与主表刷新时的加锁顺序相反。
        FileWeb files = get(FileWeb.KEY, FileWeb.class).orElseThrow(
                () -> new IllegalStateException("数据库尚未登记文件网"));
        return library -> bindLua(library, lua.kernel, files, lua.objects);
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
            var slot = slot(getter.module);
            if (slot.handle.type() == ControlPackDataImpl.class || slot.handle.type() == CommandSystemDataImpl.class) {
                // 选包有独立的失效期。把原始弱标记交给选包和内容共同管理，跨账号切换时仍能发出最后一次通知。
                return slot.read(key, args, null, (module, input, ignored) -> {
                    Module access = module instanceof ControlPackDataImpl pack ? scoped(pack)
                            : scoped((CommandSystemDataImpl) module);
                    return getter.call.read(access, input, dirty);
                }, this::valid, null);
            }
            return slot.read(key, args, dirty, getter.call, this::valid, luaBinder(slot));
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
                try {
                    if (catalog.data != null) catalog.data.close();
                } finally {
                    if (catalog.packs != null) catalog.packs.close();
                }
            } finally {
                try {
                    if (catalog.cache != null) catalog.cache.close();
                } finally {
                    if (catalog.fileWeb != null) catalog.fileWeb.close();
                }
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

        /** 保存不能触发尚未访问的代码库或文件网的实例化。 */
        public LuaCodeLibrary.Snapshot luaSnapshot() {
            StorageSlot slot;
            synchronized (this) {
                slot = slots.get(LuaCodeLibrary.KEY);
            }
            return slot == null ? null : slot.luaSnapshot();
        }

        public void save() {
            snapshot().forEach(StorageSlot::save);
        }

        public void close() {
            snapshot().forEach(StorageSlot::close);
        }
    }
}

package org.blackhuhu.commandsystem.database.table;

import org.blackhuhu.commandsystem.api.Context;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.database.bridge.BridgeFactory;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.PermissionBridge;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.file_watch.FileWatchService;
import org.blackhuhu.commandsystem.database.bridge.StorageBridges;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.register_list.DatabaseRegistryImpl;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.stream.Stream;

/** 表在整个账号生命周期内稳定，不存放当前玩家或本次请求的授权。 */
public final class AccountTable implements DataTable {
    /** 本端各表共享声明和文件服务，账号实例、存档及授权不进入这里。 */
    public record Resources(DatabaseRegistryImpl registry, FileRegistry modules, DataFileReader files,
                            FileWatchService watcher, Path storageDirectory, Consumer<BooleanSupplier> pump) {}

    private final Resources resources;
    private final String scope;
    private final CompletableFuture<Void> previousClose;
    private final Map<String, StorageSlot> roots = new ConcurrentHashMap<>();
    private volatile boolean active = true;
    private final SnapshotTree snapshots;
    private CompletableFuture<Void> drained;
    private CompletionStage<Void> closing;

    public AccountTable(Resources resources, String scope, CompletableFuture<Void> previousClose) {
        this.resources = resources;
        this.scope = scope;
        this.snapshots = new SnapshotTree(new ConfigFiles(resources.storageDirectory().resolve(scope), resources.files()));
        this.previousClose = previousClose;
    }

    public String scope() {
        return scope;
    }

    /** 服务端表的存储范围即账号 UUID。客户端只有本地作用域，不接收服务端账号。 */
    @Override public UUID getAccount() {
        return snapshots.hasWorld() ? UUID.fromString(scope) : null;
    }

    public boolean active() {
        return active;
    }

    @Override public FileRegistry fileRegistry() {
        if (!active) throw new IllegalStateException("数据表已关闭");
        return resources.modules();
    }

    /** 仅服务端在新表发布之前绑定本账号的存档。未知及未加载的模块保留原始快照。 */
    public synchronized void restore(Map<List<String>, StorageSnapshot> saved, Runnable changed) {
        if (snapshots.hasWorld() || !roots.isEmpty() || drained != null) throw new IllegalStateException("只能装入新表");
        snapshots.restore(saved, changed);
    }

    SnapshotTree.Access bind(List<String> path) { return snapshots.bind(path); }
    void discard(List<String> path) { snapshots.discard(path); }
    void beginRelease(List<String> path) { snapshots.hold(path); }
    void endRelease(List<String> path) { snapshots.resume(path); }
    void flushFiles(List<String> path) { snapshots.checkpoint(path); }

    /** 普通保存只处理已提交的变更。不会遍历、初始化或调用任何业务存储。 */
    public void checkpoint() {
        snapshots.checkpoint(List.of());
    }

    public Map<List<String>, StorageSnapshot> snapshots() {
        return snapshots.saved();
    }

    private synchronized StorageSlot root(String key) {
        if (drained != null) throw new IllegalStateException("数据表已关闭");
        if (key.isBlank()) throw new IllegalArgumentException("存储键为空");
        return roots.computeIfAbsent(key, name -> new StorageSlot(this, name,
                () -> previousClose.thenCompose(ignored -> resources.registry().get(name))));
    }

    /** 用与句柄相同的存储树定位恢复目标，保留各级注册键的原始边界。 */
    StorageSlot slot(List<String> path) {
        var slot = root(path.getFirst());
        for (int i = 1; i < path.size(); i++) slot = slot.child(path.get(i));
        return slot;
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
        return new StorageBridges<>(this, root(key), type, resources.watcher(), null);
    }

    @Override public DataHandle handle(Map<String, ? extends PermissionBridge> bridges) {
        return new IssuedHandle(bridges);
    }

    @Override public CompletionStage<Void> update(String key, DataObject data) {
        return root(key).update(data);
    }

    /** 表的初始化快照按直属存储键分组。单项更新也可直接使用 update。 */
    @Override public void init(Context context) {
        context.data().values().forEach((key, value) -> update(key, value.toJava(DataObject.class)).toCompletableFuture().join());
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
        var declared = instance == null ? resources.registry().storageType(key) : instance.getClass();
        return active && declared != null && contracts.stream().allMatch(c -> c.isAssignableFrom(declared));
    }

    @Override public boolean release(String key) {
        if (!active) return false;
        var slot = roots.get(key);
        return slot != null && slot.release();
    }

    @Override public void saveOnRelease() {
        checkpoint();
    }

    /** 只读 Module.release 是同步契约。等待异步停止期间不能占用树锁或阻塞游戏线程的任务队列。 */
    void awaitRelease(CompletableFuture<Void> stopped) {
        if (!stopped.isDone()) resources.pump().accept(stopped::isDone);
        try {
            stopped.join();
        } catch (CompletionException failure) {
            throw new IllegalStateException("释放前停止失败 " + scope, failure.getCause());
        }
    }

    /** 所有表先封闭再统一通知各实例 stop。通知之间不互相等待，也不持有表锁。 */
    public static CompletableFuture<Void> drainAll(Iterable<AccountTable> tables) {
        var shutdown = new StorageShutdown();
        var pending = new ArrayList<CompletableFuture<Void>>();
        for (var table : tables) pending.add(table.drain(shutdown));
        return shutdown.begin(pending);
    }

    private synchronized CompletableFuture<Void> drain(StorageShutdown shutdown) {
        if (drained == null) {
            snapshots.hold(List.of());
            var pending = CompletableFuture.allOf(roots.values().stream().map(slot -> slot.drain(shutdown))
                    .toArray(CompletableFuture[]::new));
            // 超时由各节点单独回退。其他停止异常仍由 finishClose 按树上报。
            drained = CompletableFuture.allOf(previousClose, pending.handle((unused, failure) -> null));
        }
        return drained;
    }

    public CompletionStage<Void> close() {
        var done = drainAll(List.of(this));
        synchronized (this) {
            if (closing == null) closing = done.thenRun(this::finishClose);
            return closing;
        }
    }

    /** 先结算所有停止结果并收回节点，再统一保存，避免配置写入异常掩盖停止异常。 */
    private void finishClose() {
        active = false;
        IllegalStateException failures = null;
        for (var slot : roots.values()) {
            try {
                slot.finishClose();
            } catch (RuntimeException failure) {
                if (failures == null) failures = new IllegalStateException("关闭账号数据表失败 " + scope);
                failures.addSuppressed(failure);
            }
        }
        snapshots.close();
        try {
            checkpoint();
        } catch (RuntimeException failure) {
            if (failures == null) throw failure;
            failures.addSuppressed(failure);
        }
        if (failures != null) throw failures;
    }
}

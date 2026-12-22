package org.blackhuhu.commandsystem.database;

import net.minecraft.util.thread.BlockableEventLoop;
import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;
import org.blackhuhu.commandsystem.api.database.cache.BakeWorker;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.handle.CrossSideHandle;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity.PlayerIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.file_watch.FileWatchService;
import org.blackhuhu.commandsystem.database.account.Binding;
import org.blackhuhu.commandsystem.database.account.DatabaseSide;
import org.blackhuhu.commandsystem.database.cache.SystemBaker;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.database.server.AccountSavedData;
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.blackhuhu.commandsystem.database.table.StorageStartup;
import org.blackhuhu.commandsystem.network.database.ServerSession;
import org.blackhuhu.commandsystem.util.Side;
import org.jetbrains.annotations.ApiStatus;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** 绑定与表分开管理。断线和换号撤销本次授权，销毁账号才移除表。 */
public final class ServerAccountManager extends DatabaseSide
        implements org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.ServerAccountManager {
    private static volatile ServerAccountManager instance;

    private static final System.Logger LOG = System.getLogger(ServerAccountManager.class.getName());
    private final AccountSavedData saved;
    private final Map<UUID, AccountTable> tables = new HashMap<>();
    private final Map<UUID, UUID> players = new HashMap<>();
    private final Map<UUID, Binding> active = new HashMap<>();
    private final Set<AccountTable> dirtyTables = ConcurrentHashMap.newKeySet();
    private final Set<CompletableFuture<Void>> retiring = ConcurrentHashMap.newKeySet();
    private volatile boolean closing;
    private boolean startupRequested;
    private Consumer<UUID> changed = id -> {};

    private ServerAccountManager(AccountSavedData saved, Path config, DataFileReader files, FileWatchService watcher) {
        super(Side.SERVER, saved.snapshot().system().toString(), config, files, watcher);
        this.saved = saved;
        restore(system.table(), saved.snapshot().system());
        Load();
        saved.beforeSave(this::save);
    }

    /** 仅供服务端事件订阅类接线，账号表和绑定始终由管理器持有。 */
    @ApiStatus.Internal
    public abstract static class Lifecycle {
        protected static void startServer(AccountSavedData saved, Path config, DataFileReader files,
                                          FileWatchService watcher, BlockableEventLoop<?> loop, Consumer<UUID> changed) {
            start(saved, config, files, watcher);
            current().gameThread(loop);
            current().onBindingChanged(changed);
        }

        protected static void worldReady(Consumer<BooleanSupplier> pump) {
            var server = current();
            server.restoreRunning(pump);
            server.baking.warmUp();
        }

        protected static ServerSession connectPlayer(UUID player, Consumer<Part> output, Executor main) {
            return current().connect(player, output, main);
        }

        protected static void loginPlayer(UUID player) { current().login(player); }
        protected static void disconnectPlayer(UUID player) { current().disconnect(player); }
        protected static void stopServer(Consumer<BooleanSupplier> pump) { stop(pump); }
    }

    /** 对外只返回用户定义的服务端账号接口。 */
    public static org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.ServerAccountManager getInstance() {
        return current();
    }

    static ServerAccountManager current() {
        var current = instance;
        if (current == null) throw new IllegalStateException("服务端数据库未运行");
        return current;
    }

    /** 仅由逻辑服务端启动事件装配。 */
    static synchronized void start(AccountSavedData saved, Path config, DataFileReader files, FileWatchService watcher) {
        if (instance != null) throw new IllegalStateException("服务端数据库已启动");
        instance = new ServerAccountManager(saved, config, files, watcher);
    }

    /** 停止发布当前实例，再释放本轮数据表和后台任务。 */
    static void stop() { stop(null); }

    private static synchronized void stop(Consumer<BooleanSupplier> pump) {
        var current = instance;
        instance = null;
        if (current != null) current.close(pump);
    }

    SystemBaker baking() { return baking; }
    BakeWorker worker() { return worker; }

    /** 仅世界就绪事件调用。正常 Load、换号和登录都不重新启动长期任务。 */
    void restoreRunning(Consumer<BooleanSupplier> pump) {
        synchronized (this) {
            if (closing || startupRequested) return;
            startupRequested = true;
        }
        // init 和 start 可能再次访问管理器，等待期间不得持有账号锁。
        StorageStartup.run(system.table(), id -> closing ? null : findTable(id), pump);
    }

    ServerSession connect(UUID player, Consumer<Part> output, Executor main) {
        return new ServerSession(() -> playerEntry(() -> player, true), registry::bakeKeys, output, main);
    }

    synchronized void onBindingChanged(Consumer<UUID> changed) {
        this.changed = changed;
    }

    /** 从本存档恢复账号及玩家绑定，原先签发的桥失效。 */
    @Override public synchronized void Load() {
        if (closing || !system.valid()) throw new IllegalStateException("数据库已关闭");
        var state = saved.snapshot();
        active.values().forEach(Binding::revoke);
        active.clear();
        tables.entrySet().removeIf(entry -> {
            if (state.accounts().contains(entry.getKey())) return false;
            retire(entry.getValue());
            return true;
        });
        state.accounts().forEach(id -> tables.computeIfAbsent(id, this::createTable));
        players.clear();
        players.putAll(state.players());
        players.forEach((id, account) -> active.put(id, new Binding(tables.get(account), this)));
        players.keySet().forEach(changed);
    }

    private AccountTable createTable(UUID id) {
        var table = newTable(id.toString());
        restore(table, id);
        return table;
    }

    private void restore(AccountTable table, UUID id) {
        table.restore(saved.modules(id), () -> dirtyTables.add(table));
    }

    /** 绑定关系在变更时已登记。普通保存只取有节点提交的表，先摘除再保存，期间的新提交留给下一轮。 */
    @Override public void save() {
        if (closing) return;
        IllegalStateException failures = null;
        for (var table : Set.copyOf(dirtyTables)) {
            var id = table.getAccount();
            synchronized (this) {
                if (closing) return;
                if (!dirtyTables.remove(table) || findTable(id) != table) continue;
            }
            try {
                table.checkpoint();
            } catch (RuntimeException failure) {
                if (failures == null) failures = new IllegalStateException("部分账号配置保存失败，将在下次保存时重试");
                failures.addSuppressed(failure);
                dirtyTables.add(table);
            }
            synchronized (this) {
                if (!closing && findTable(id) == table) saved.storeModules(id, table.snapshots());
            }
        }
        if (failures != null) throw failures;
    }

    private Map<UUID, AccountTable> allTables() {
        var all = new HashMap<>(tables);
        all.put(saved.snapshot().system(), system.table());
        return all;
    }

    /** @throws NoSuchElementException 玩家没有有效的账号绑定 */
    @Override public synchronized UUID getAccountUuid(PlayerIdentity identity) {
        var account = players.get(player(identity));
        if (account == null) throw new NoSuchElementException("玩家没有账号");
        return account;
    }

    /** @throws NoSuchElementException 账号不存在或已销毁 */
    @Override public DataTable getDataTable(UUID id) {
        var table = findTable(id);
        if (table == null) throw new NoSuchElementException("账号不存在");
        return table;
    }

    private synchronized AccountTable findTable(UUID id) {
        if (saved.snapshot().system().equals(id)) return system.table();
        return tables.get(id);
    }

    /** 为尚未绑定账号的玩家创建账号。 */
    @Override public synchronized boolean createAccount(PlayerIdentity identity) {
        UUID player = player(identity);
        if (closing || !system.valid() || player == null || players.containsKey(player)) return false;
        UUID id = UUID.randomUUID();
        tables.put(id, createTable(id));
        bind(player, id);
        return true;
    }

    /** 将玩家绑定至已有玩家账号。系统账号不能绑定给玩家。 */
    @Override public synchronized boolean setAccount(PlayerIdentity identity, UUID id) {
        UUID player = player(identity);
        if (closing || player == null || !tables.containsKey(id)) return false;
        if (!id.equals(players.get(player)) || !active.containsKey(player)) bind(player, id);
        return true;
    }

    private void bind(UUID player, UUID id) {
        disconnect(player);
        players.put(player, id);
        active.put(player, new Binding(tables.get(id), this));
        saved.store(tables.keySet(), players);
        changed.accept(player);
    }

    /** 连接层传入实际玩家 UUID。已有账号只恢复授权，初次登录创建独立账号。 */
    synchronized void login(UUID player) {
        if (closing) return;
        UUID id = players.get(player);
        if (id == null) createAccount(() -> player);
        else bind(player, id);
    }

    synchronized void disconnect(UUID player) {
        Binding old = active.remove(player);
        if (old != null) old.revoke();
    }

    synchronized boolean destroy(UUID id) {
        if (closing) return false;
        var table = tables.remove(id);
        if (table == null) return false;
        var affected = players.entrySet().stream().filter(entry -> id.equals(entry.getValue()))
                .map(Map.Entry::getKey).toList();
        for (UUID player : affected) {
            disconnect(player);
            players.remove(player);
        }
        saved.store(tables.keySet(), players);
        discardCache(table);
        retire(table);
        affected.forEach(changed);
        return true;
    }

    /** 销毁的账号不再写回存档，关服时仍要等已经开始的释放工作结束。 */
    private void retire(AccountTable table) {
        var end = table.close().toCompletableFuture();
        retiring.add(end);
        end.whenComplete((ignored, failure) -> {
            dirtyTables.remove(table);
            retiring.remove(end);
            if (failure != null) LOG.log(System.Logger.Level.ERROR, "销毁账号时释放失败", failure);
        });
    }

    private static UUID player(PlayerIdentity identity) {
        return identity == null || identity instanceof CallIdentity.SystemIdentity ? null : identity.playerUuid();
    }

    /** 一个连接世代只持有签发时捕获的绑定。换号通知尚在排队时，旧请求也不能选中新表。 */
    private synchronized CrossSideHandle playerEntry(PlayerIdentity identity, boolean remoteRequest) {
        UUID id = player(identity);
        Binding binding = active.get(id);
        return (key, data) -> {
            LOG.log(System.Logger.Level.DEBUG, "玩家申请句柄 {0} / {1}", id, key);
            return registry.issue(binding, key, data, remoteRequest);
        };
    }

    /**
     * 按已核验的身份证选表并同步签发句柄，不等待数据加载。
     * 身份、绑定或键无效，或申请被拒绝时，返回带错误码且不含桥的句柄。
     */
    @Override public DataHandle call(CallIdentity identity, String key, DataObject data) {
        if (closing) return IssuedHandle.rejected("NO_BINDING");
        if (identity instanceof PlayerIdentity playerIdentity) return playerEntry(playerIdentity, false).getHandle(key, data);
        if (identity instanceof CallIdentity.SystemIdentity) return registry.issue(system, key, data);
        return IssuedHandle.rejected("NO_IDENTITY");
    }

    @Override protected void close(Consumer<BooleanSupplier> pump) {
        Map<UUID, AccountTable> all;
        synchronized (this) {
            if (closing) return;
            closing = true;
            saved.beforeSave(null);
            saved.store(tables.keySet(), players);
            all = allTables();
        }
        // 不能持有账号锁等待。已经完成异步准备的写入还要在 Binding.commit 中复核并提交。
        var pending = new ArrayList<>(retiring);
        pending.add(AccountTable.drainAll(all.values()));
        var drained = CompletableFuture.allOf(pending.toArray(CompletableFuture[]::new));
        try {
            if (pump != null) pump.accept(drained::isDone);
            drained.join();
        } finally {
            synchronized (this) {
                system.revoke();
                active.values().forEach(Binding::revoke);
                active.clear();
                tables.clear();
            }
            try {
                CompletableFuture.allOf(all.entrySet().stream()
                        .map(entry -> entry.getValue().close().whenComplete((ignored, failure) ->
                                saved.storeModules(entry.getKey(), entry.getValue().snapshots())).toCompletableFuture())
                        .toArray(CompletableFuture[]::new)).join();
            } finally {
                dirtyTables.clear();
                worker.close();
            }
        }
    }
}

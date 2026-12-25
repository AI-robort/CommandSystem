package org.blackhuhu.commandsystem.database;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.database.handle.CrossSideHandle;
import org.blackhuhu.commandsystem.api.database.storage.StartupPlan;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity.PlayerIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.database.file.build;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.database.server.WorldAccounts;
import org.blackhuhu.commandsystem.database.server.StartupStorage;
import org.blackhuhu.commandsystem.database.table.AccountPack;
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.blackhuhu.commandsystem.database.table.NodeSnapshot;
import org.blackhuhu.commandsystem.database.table.TableShutdown;
import org.blackhuhu.commandsystem.register_list.ServerConfig;
import org.blackhuhu.commandsystem.subsystem.control_pack.ControlPack;
import org.blackhuhu.commandsystem.subsystem.control_pack.ControlPackHandle.Approval;
import org.blackhuhu.commandsystem.util.Side;
import org.jetbrains.annotations.ApiStatus;

import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

/** 主世界持有账号和玩家映射。一次玩家绑定有自己的签发视图，失效时不销毁原账号表。 */
public final class ServerAccountManager extends AbstractDatabaseManager
        implements org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.ServerAccountManager {
    private static volatile ServerAccountManager instance;
    private static final System.Logger LOG = System.getLogger(ServerAccountManager.class.getName());
    private final MinecraftServer server;
    private final WorldAccounts world;
    private final Map<UUID, AccountTable> accounts = new LinkedHashMap<>();
    private final Map<UUID, UUID> players = new LinkedHashMap<>();
    private final Map<UUID, AccountTable> selected = new LinkedHashMap<>();
    // 由玩家绑定的最后一次解除决定顺序。断线只撤销签发视图，不影响此队列。
    private final LinkedHashSet<UUID> uncontrolled = new LinkedHashSet<>();
    private final IntSupplier limit;
    /** 无账号的本端公共读取共用一个只读上下文，不分配 UUID，不进入账号表集合或世界存档。 */
    private final AccountTable publicReads;
    private final Consumer<UUID> switched;
    private UUID system;
    private volatile boolean stopping;

    private ServerAccountManager(MinecraftServer server, WorldAccounts world, Consumer<UUID> switched, IntSupplier limit) {
        super(Side.SERVER);
        this.server = server;
        this.world = world;
        this.switched = switched;
        this.limit = limit;
        publicReads = table(null, false, Map.of(), () -> {});
        Load();
    }

    public static org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.ServerAccountManager getInstance() {
        var current = instance;
        if (current == null) throw new IllegalStateException("服务端数据库未启动");
        return current;
    }

    @Override public synchronized DataTable getSystemAccount() { return getDataTable(system); }

    @Override public DataHandle call(CallIdentity identity, String key, DataObject data) {
        if (identity instanceof CallIdentity.SystemIdentity && !(identity instanceof PlayerIdentity))
            return stopping ? IssuedHandle.reject("REAPPLY") : issueSystem(key, data);
        if (!(identity instanceof PlayerIdentity player) || identity instanceof CallIdentity.SystemIdentity)
            return IssuedHandle.reject("FORBIDDEN");
        return issuePlayer(player.playerUuid(), false).getHandle(key, data);
    }

    private CrossSideHandle issuePlayer(UUID player, boolean remote) {
        AccountTable view;
        synchronized (this) {
            if (player == null) return (key, data) -> IssuedHandle.reject("FORBIDDEN");
            var id = players.get(player);
            var owner = id == null ? publicReads : accounts.get(id);
            if (stopping || owner == null || system.equals(id)) return (key, data) -> IssuedHandle.reject("REAPPLY");
            view = selected.computeIfAbsent(player, ignored -> owner.bind(player));
        }
        return (key, data) -> !stopping && view.valid()
                ? IssuedHandle.issue(getRegistry(), view, key, data, remote) : IssuedHandle.reject("REAPPLY");
    }

    @Override public UUID getAccountUuid(PlayerIdentity identity) {
        var player = Objects.requireNonNull(identity).playerUuid();
        synchronized (this) {
            var id = players.get(player);
            if (id == null || stopping) throw new NoSuchElementException("玩家没有有效账号绑定");
            return id;
        }
    }

    @Override public synchronized DataTable getDataTable(UUID id) {
        var table = accounts.get(id);
        if (table == null || stopping) throw new NoSuchElementException("账号不存在或世界已关闭");
        return table;
    }

    @Override public boolean createAccount(PlayerIdentity identity) {
        var player = identity == null ? null : identity.playerUuid();
        return player != null && !IssuedHandle.failed(create(player, null, null, null));
    }

    /** 兼容原来的显式空账号创建。选包每次都生成新表，绑定原样保留到所有校验通过。 */
    private DataObject create(UUID player, AccountTable issuer, Approval approval,
                              AccountTable.ConnectionChange connection) {
        String key = approval == null ? null : approval.key();
        var initial = AccountPack.initial(key);
        var reply = new org.blackhuhu.commandsystem.util.data_object.DataObject();
        if (key != null) reply.put(ControlPack.SELECTION, key);
        Runnable notify;
        var retired = new LinkedHashMap<UUID, AccountTable>();
        synchronized (this) {
            if (stopping || (issuer == null ? players.containsKey(player) : selected.get(player) != issuer || !issuer.valid())
                    || connection != null && !connection.live().getAsBoolean() || approval != null && !approval.valid())
                return IssuedHandle.error("REAPPLY");
            // accounts 含系统账号，补入一个新账号后，需释放的数量恰为 size - limit。
            int needed = accounts.size() - limit.getAsInt();
            if (needed > uncontrolled.size()) return IssuedHandle.error("ACCOUNT_LIMIT");
            for (var candidate : uncontrolled) {
                if (retired.size() >= needed) break;
                if (candidate.equals(system) || players.containsValue(candidate)) continue;
                retired.put(candidate, accounts.get(candidate));
            }
            if (retired.size() < needed) return IssuedHandle.error("ACCOUNT_LIMIT");
            UUID id;
            do { id = UUID.randomUUID(); } while (accounts.containsKey(id));
            var fresh = table(id, false, initial, world::changed);
            retired.keySet().forEach(accounts::remove);
            uncontrolled.removeAll(retired.keySet());
            accounts.put(id, fresh);
            notify = selected.containsKey(player) ? invalidate(player) : null;
            control(player, id);
        }
        if (notify != null) {
            notify.run();
            if (connection != null) connection.confirm().run();
            else switched.accept(player);
        }
        if (!retired.isEmpty()) retire(retired);
        return reply;
    }

    private void control(UUID player, UUID id) {
        var previous = players.put(player, id);
        uncontrolled.remove(id);
        if (previous != null && !players.containsValue(previous)) uncontrolled.add(previous);
        world.changed();
    }

    private void retire(Map<UUID, AccountTable> retired) {
        // 被替换的账号仍独立运行，只有实际淘汰的表才进入停止流程。
        TableShutdown.finish(retired.values(), server, Map.of());
        AccountTable root;
        synchronized (this) { root = accounts.get(system); }
        if (root == null || !root.snapshots().containsKey(List.of(StartupPlan.KEY))) return;
        root.getDataStorage(StartupPlan.KEY).thenCompose(storage -> root.getDataNode(StartupPlan.KEY)
                .thenAccept(node -> {
                    if (storage instanceof StartupStorage plan) plan.forget(node, retired.keySet());
                })).exceptionally(error -> {
                    LOG.log(System.Logger.Level.WARNING, "清理已回收账号的启动记录失败", error);
                    return null;
                });
    }

    @Override public boolean setAccount(PlayerIdentity identity, UUID id) {
        var player = identity == null ? null : identity.playerUuid();
        Runnable notify;
        synchronized (this) {
            if (stopping || player == null || system.equals(id) || !accounts.containsKey(id)) return false;
            if (id.equals(players.get(player))) return true;
            notify = invalidate(player);
            control(player, id);
        }
        notify.run();
        switched.accept(player);
        return true;
    }

    private synchronized Runnable invalidate(UUID player) {
        var old = selected.remove(player);
        return old == null ? () -> {} : old.revoke();
    }

    @Override public synchronized void Load() {
        if (stopping) throw new IllegalStateException("服务端数据库已关闭");
        if (system != null) return;
        var image = world.last();
        system = image.system();
        players.putAll(image.bindings());
        uncontrolled.addAll(image.uncontrolled());
        image.tables().forEach((id, records) -> accounts.put(id, table(id, system.equals(id), records, world::changed)));
        world.attach(this::snapshot);
    }

    private synchronized WorldAccounts.Image snapshot() {
        var records = new LinkedHashMap<UUID, Map<List<String>, NodeSnapshot>>();
        accounts.forEach((id, table) -> records.put(id, table.snapshots()));
        return new WorldAccounts.Image(system, players, records, List.copyOf(uncontrolled));
    }

    @Override public void save() {
        if (stopping) return;
        world.changed();
        if (server != null) server.execute(() -> {
            if (!stopping) server.overworld().getDataStorage().save();
        });
    }

    private void stopAccounts() {
        synchronized (this) {
            if (stopping) return;
            stopping = true;
        }
        publicReads.close();
        var finalTables = TableShutdown.finish(List.copyOf(accounts.values()), server, world.last().tables());
        world.freeze(new WorldAccounts.Image(system, players, finalTables, List.copyOf(uncontrolled)));
        synchronized (this) {
            selected.clear();
            uncontrolled.clear();
            accounts.clear();
        }
    }

    private void restore() {
        if (!world.last().tables().get(system).containsKey(List.of(StartupPlan.KEY))) return;
        var root = getSystemAccount();
        root.getDataStorage(StartupPlan.KEY).thenCompose(storage -> root.getDataNode(StartupPlan.KEY)
                .thenApply(node -> ((StartupPlan) storage).targets(node))).thenCompose(targets -> {
            var prepared = new ArrayList<CompletableFuture<Runnable>>();
            for (var target : targets) {
                AccountTable account;
                synchronized (this) { account = accounts.get(target.account()); }
                if (account == null || stopping) continue;
                prepared.add(account.prepareStart(target.path()).exceptionally(failure -> {
                    LOG.log(System.Logger.Level.WARNING, "恢复账号分支失败 " + target, failure);
                    return () -> {};
                }).toCompletableFuture());
            }
            return CompletableFuture.allOf(prepared.toArray(CompletableFuture[]::new)).thenRunAsync(() -> {
                if (stopping) return;
                for (var start : prepared) {
                    try { start.join().run(); }
                    catch (RuntimeException failure) { LOG.log(System.Logger.Level.WARNING, "启动常驻任务失败", failure); }
                }
            }, server);
        }).exceptionally(failure -> {
            LOG.log(System.Logger.Level.WARNING, "恢复系统启动清单失败", failure);
            return null;
        });
    }

    @ApiStatus.Internal
    public static final class Lifecycle {
        private Lifecycle() {}

        public static void resourcesChanged() {
            var current = instance;
            if (current != null && !current.stopping) current.resourcesChanged();
        }

        public static void start() { start(null, new WorldAccounts(), ignored -> {}); }

        public static void start(MinecraftServer server, Consumer<UUID> switched) {
            var storage = server.overworld().getDataStorage();
            var data = storage.get(WorldAccounts.FACTORY, build.ACCOUNTS.directory());
            if (data == null) {
                // DimensionDataStorage 对损坏和缺失都返回 null。不能用新建的空表覆盖已有文件。
                var file = build.ACCOUNTS.resolve(server.getWorldPath(LevelResource.ROOT));
                if (!Files.notExists(file)) throw new IllegalStateException("账号存档读取失败，保留原文件 " + file);
                data = new WorldAccounts();
                storage.set(build.ACCOUNTS.directory(), data);
            }
            start(server, data, switched);
        }

        public static synchronized void start(MinecraftServer server, WorldAccounts data, Consumer<UUID> switched) {
            start(server, data, switched, ServerConfig::worldAccountLimit);
        }

        public static synchronized void start(MinecraftServer server, WorldAccounts data, Consumer<UUID> switched,
                                              IntSupplier limit) {
            if (instance != null) throw new IllegalStateException("服务端数据库已启动");
            instance = new ServerAccountManager(server, data, switched, limit);
        }

        /** 发起人取自授权视图，外部业务参数不能指定玩家、账号或存档。 */
        public static CompletionStage<DataObject> select(AccountTable issuer, Approval approval,
                                                         AccountTable.ConnectionChange connection) {
            var manager = instance;
            if (manager == null || approval == null || !issuer.valid()
                    || !(issuer.commandIdentity() instanceof PlayerIdentity identity))
                return IssuedHandle.failure("REAPPLY");
            return CompletableFuture.supplyAsync(() -> manager.create(identity.playerUuid(), issuer, approval, connection),
                    manager.server == null ? Runnable::run : manager.server);
        }

        /** 在同一次选表中取得签发入口和绑定状态，避免建号恰好发生在两次查询之间。 */
        public record RemoteBinding(CrossSideHandle issuer, boolean bound, String pack) {}

        public static RemoteBinding binding(UUID player) {
            var current = instance;
            if (current == null)
                return new RemoteBinding((key, data) -> IssuedHandle.reject("DISCONNECTED"), false, null);
            synchronized (current) {
                var owner = current.stopping ? null : current.accounts.get(current.players.get(player));
                return new RemoteBinding(current.issuePlayer(player, true), owner != null,
                        owner == null ? null : AccountPack.key(owner));
            }
        }

        public static CrossSideHandle remote(UUID player) { return binding(player).issuer(); }

        public static boolean accountId(UUID id) {
            var current = instance;
            if (current == null) return false;
            synchronized (current) { return current.accounts.containsKey(id); }
        }

        public static void disconnect(UUID player) {
            var current = instance;
            if (current != null) current.invalidate(player).run();
        }

        public static void restore() {
            var current = instance;
            if (current != null && current.server != null) current.restore();
        }

        public static void stopping() {
            var current = instance;
            if (current != null) current.stopAccounts();
        }

        public static void stop() {
            var current = instance;
            if (current == null) return;
            current.drainBake();
            synchronized (Lifecycle.class) {
                if (instance != current) return;
                current.stopAccounts();
                instance = null;
                current.closeRegistry();
            }
        }
    }
}

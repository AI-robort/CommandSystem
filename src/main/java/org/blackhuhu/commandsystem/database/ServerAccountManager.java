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
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.blackhuhu.commandsystem.database.table.NodeSnapshot;
import org.blackhuhu.commandsystem.database.table.TableShutdown;
import org.blackhuhu.commandsystem.util.Side;
import org.jetbrains.annotations.ApiStatus;

import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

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
    /** 无账号的本端公共读取共用一个只读上下文，不分配 UUID，不进入账号表集合或世界存档。 */
    private final AccountTable publicReads;
    private final Consumer<UUID> switched;
    private UUID system;
    private volatile boolean stopping;

    private ServerAccountManager(MinecraftServer server, WorldAccounts world, Consumer<UUID> switched) {
        super(Side.SERVER);
        this.server = server;
        this.world = world;
        this.switched = switched;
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
        Runnable notify;
        synchronized (this) {
            if (stopping || player == null || players.containsKey(player)) return false;
            UUID id;
            do { id = UUID.randomUUID(); } while (accounts.containsKey(id));
            accounts.put(id, table(id, false, Map.of(), world::changed));
            notify = selected.containsKey(player) ? invalidate(player) : null;
            players.put(player, id);
            world.changed();
        }
        if (notify != null) {
            notify.run();
            switched.accept(player);
        }
        return true;
    }

    @Override public boolean setAccount(PlayerIdentity identity, UUID id) {
        var player = identity == null ? null : identity.playerUuid();
        Runnable notify;
        synchronized (this) {
            if (stopping || player == null || system.equals(id) || !accounts.containsKey(id)) return false;
            if (id.equals(players.get(player))) return true;
            notify = invalidate(player);
            players.put(player, id);
            world.changed();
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
        image.tables().forEach((id, records) -> accounts.put(id, table(id, system.equals(id), records, world::changed)));
        world.attach(this::snapshot);
    }

    private synchronized WorldAccounts.Image snapshot() {
        var records = new LinkedHashMap<UUID, Map<List<String>, NodeSnapshot>>();
        accounts.forEach((id, table) -> records.put(id, table.snapshots()));
        return new WorldAccounts.Image(system, players, records);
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
        world.freeze(new WorldAccounts.Image(system, players, finalTables));
        synchronized (this) {
            selected.clear();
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
            if (instance != null) throw new IllegalStateException("服务端数据库已启动");
            instance = new ServerAccountManager(server, data, switched);
        }

        /** 在同一次选表中取得签发入口和绑定状态，避免建号恰好发生在两次查询之间。 */
        public record RemoteBinding(CrossSideHandle issuer, boolean bound) {}

        public static RemoteBinding binding(UUID player) {
            var current = instance;
            if (current == null)
                return new RemoteBinding((key, data) -> IssuedHandle.reject("DISCONNECTED"), false);
            synchronized (current) {
                return new RemoteBinding(current.issuePlayer(player, true),
                        !current.stopping && current.players.containsKey(player));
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

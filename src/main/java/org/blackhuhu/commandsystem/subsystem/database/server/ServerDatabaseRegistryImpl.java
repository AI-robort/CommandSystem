package org.blackhuhu.commandsystem.subsystem.database.server;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.lua.LuaKernel;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.file_web.FileWeb;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaCodeLibrary;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.PackChoice;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.PackSelection;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.PackState;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.Tag;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.DirtyListeners;
import org.blackhuhu.commandsystem.subsystem.database.lua_code_library.LuaCodeLibraryImpl;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/** 每个服务端一张主表。调用入口捕获绑定版本，异步返回时仍使用同一份授权。 */
public final class ServerDatabaseRegistryImpl extends DatabaseRegistryImpl implements ServerDatabaseRegistry {
    record Binding(UUID player, UUID account, long epoch) {}
    record SessionState(Binding binding, PackChoice pack) {}
    record Index(long revision, Map<UUID, DataObject> accounts, Map<UUID, DataObject> players,
                 Map<UUID, LuaCodeLibrary.Snapshot> lua) {}

    private enum Scope { MASTER, PLAYER, STORAGE, SCRIPT }

    private static final class Accounts {
        final Map<UUID, DataObject> byAccount = new HashMap<>();
        final Map<UUID, DataObject> byPlayer = new HashMap<>();
        final Map<UUID, PackChoice> choices = new HashMap<>();
        // 一个玩家的本次绑定可持有多个已授权的账号存储入口。切号时只撤销该玩家的入口。
        final Map<UUID, Map<UUID, PackState>> playerPacks = new HashMap<>();
        // 持久脚本固定在原账号，不跟随玩家切号。
        final Map<UUID, PackState> scriptPacks = new HashMap<>();
        final Map<UUID, Storage> stores = new HashMap<>();
        final Map<UUID, LuaCodeLibrary.Snapshot> unloaded = new HashMap<>();
        final Set<UUID> replay = new LinkedHashSet<>();
        // 变更通知也会检查版本，不能在数据源持锁时反向获取账号锁。
        final Map<UUID, Long> epochs = new ConcurrentHashMap<>();
        final AtomicLong revision = new AtomicLong();
        DataObject initial;

        Binding current(UUID player) {
            DataObject account = byPlayer.get(player);
            return new Binding(player, account == null ? null : account.get(ACCOUNT_ID, UUID.class),
                    epochs.getOrDefault(player, 0L));
        }

        void changePack(UUID player, UUID id, String key, List<DirtyListeners> notify) {
            var old = choices.getOrDefault(id, PackChoice.NONE);
            if (Objects.equals(old.key(), key)) return;
            choices.put(id, new PackChoice(key, Math.incrementExact(old.version())));
            var bound = playerPacks.get(player);
            if (bound != null) retire(bound.remove(id), notify);
            retire(scriptPacks.remove(id), notify);
        }

        static void retire(PackState state, List<DirtyListeners> notify) {
            if (state != null) notify.add(state.retire());
        }
    }

    private final Accounts accounts;
    private final Binding binding;
    private final Scope scope;
    private final BooleanSupplier connected;

    /** 宿主持有的主表可管理账号，本身不代表任何玩家。 */
    public ServerDatabaseRegistryImpl() {
        super(true);
        accounts = new Accounts();
        binding = null;
        scope = Scope.MASTER;
        connected = () -> true;
    }

    private ServerDatabaseRegistryImpl(ServerDatabaseRegistryImpl master, Binding binding, Scope scope,
                                       BooleanSupplier connected) {
        super(master);
        this.accounts = master.accounts;
        this.binding = binding;
        this.scope = scope;
        this.connected = connected;
    }

    /** 宿主从实际会话取玩家 UUID。未选账号时允许首次建号，不能读取存储。 */
    public ServerDatabaseRegistry forPlayer(UUID playerId) {
        return new ServerDatabaseRegistryImpl(this, current(playerId), Scope.PLAYER, () -> true);
    }

    Binding current(UUID playerId) {
        checkOwner();
        synchronized (accounts) {
            return accounts.current(Objects.requireNonNull(playerId));
        }
    }

    /** 网络接收方一次取得匹配的账号绑定与选包版本，避免切号期间拼出混合快照。 */
    SessionState sessionState(UUID playerId) {
        checkOwner();
        synchronized (accounts) {
            var current = accounts.current(Objects.requireNonNull(playerId));
            return new SessionState(current, accounts.choices.getOrDefault(current.account(), PackChoice.NONE));
        }
    }

    /** 仅供持有主表的宿主按真实玩家检查跨端授权。 */
    public Tag accountTag(UUID playerId) {
        Binding current = current(playerId);
        return current.account == null ? null : new Tag(current.account, current.epoch);
    }

    @Override
    protected UUID cachePlayer() { return binding == null ? null : binding.player(); }

    @Override
    public PackSelection packSelection() {
        synchronized (accounts) {
            UUID id = selected();
            String key = accounts.choices.getOrDefault(id, PackChoice.NONE).key();
            if (key == null) throw new IllegalStateException("账号尚未选择控制包");
            var states = scope == Scope.SCRIPT ? accounts.scriptPacks
                    : accounts.playerPacks.computeIfAbsent(binding.player, ignored -> new HashMap<>());
            return states.computeIfAbsent(id, ignored -> new PackState(key)).capture(this::valid);
        }
    }

    ServerDatabaseRegistry bound(Binding selected, BooleanSupplier connected) {
        checkOwner();
        return new ServerDatabaseRegistryImpl(this, selected, Scope.STORAGE, connected);
    }

    long revision() {
        return accounts.revision.get();
    }

    /** 只在世界保存时复制索引，序列化在账号锁外执行。 */
    Index snapshot() {
        long revision;
        Map<UUID, DataObject> profiles, players;
        Map<UUID, Storage> stores;
        Map<UUID, LuaCodeLibrary.Snapshot> lua;
        synchronized (accounts) {
            checkOwner();
            // 先取版本。保存期间仍发生的脚本写入留到下一次保存。
            revision = revision();
            profiles = Map.copyOf(accounts.byAccount);
            players = Map.copyOf(accounts.byPlayer);
            stores = Map.copyOf(accounts.stores);
            lua = new HashMap<>(accounts.unloaded);
        }
        stores.forEach((id, store) -> {
            var snapshot = store.luaSnapshot();
            if (snapshot != null) lua.put(id, snapshot);
        });
        return new Index(revision, profiles, players, Map.copyOf(lua));
    }

    /** 读档仅保存快照。没有待重跑请求的账号继续按普通 get 路径惰性装载。 */
    void restoreLua(UUID id, LuaCodeLibrary.Snapshot snapshot) {
        synchronized (accounts) {
            checkOwner();
            if (!accounts.byAccount.containsKey(id) || accounts.unloaded.putIfAbsent(id, snapshot) != null) {
                throw new IllegalArgumentException("Lua 存档账号无效或重复 " + id);
            }
            if (!snapshot.pendingCalls().isEmpty()) accounts.replay.add(id);
        }
    }

    @Override
    protected void bindLua(LuaCodeLibraryImpl library, LuaKernel kernel, FileWeb files, DataObjectCodec objects) {
        UUID id = selected();
        // 账号脚本可以跨连接执行。它只能访问最初绑定的账号，不能跟随玩家切号或管理账号。
        var database = new ServerDatabaseRegistryImpl(this, binding, Scope.SCRIPT, () -> true);
        library.bind(kernel, database, files, objects, accounts.revision::incrementAndGet);
        LuaCodeLibrary.Snapshot saved;
        synchronized (accounts) {
            saved = accounts.unloaded.get(id);
        }
        if (saved != null) {
            library.restore(saved);
            synchronized (accounts) {
                accounts.unloaded.remove(id);
            }
        }
    }

    /** 宿主在后端就绪后调用。只消费读档带入的清单，不重新提交游戏中产生的新帧。 */
    public void replayLua() {
        List<UUID> ids;
        synchronized (accounts) {
            checkOwner();
            ids = List.copyOf(accounts.replay);
        }
        for (UUID id : ids) {
            storageByAccount(id).orElseThrow().get(LuaCodeLibrary.KEY, LuaCodeLibrary.class)
                    .orElseThrow(() -> new IllegalStateException("数据库尚未登记 Lua 代码库")).replayPendingCalls();
            synchronized (accounts) {
                accounts.replay.remove(id);
            }
        }
    }

    @Override
    protected boolean valid() {
        return super.valid() && connected.getAsBoolean() && (binding == null || scope == Scope.SCRIPT
                || accounts.epochs.getOrDefault(binding.player, 0L) == binding.epoch);
    }

    private void manage(UUID player) {
        checkAccess();
        if (scope != Scope.MASTER && (scope != Scope.PLAYER || !binding.player.equals(player))) {
            throw new SecurityException("没有目标玩家的账号管理权限");
        }
    }

    private UUID selected() {
        checkAccess();
        if (binding == null || binding.account == null) throw new SecurityException("本次调用未绑定账号");
        return binding.account;
    }

    @Override
    protected Storage storage(boolean create) {
        synchronized (accounts) {
            UUID id = selected();
            if (!create) return accounts.stores.get(id);
            return accounts.stores.computeIfAbsent(id, ignored -> {
                var storage = new Storage();
                if (accounts.initial != null) storage.init(accounts.initial);
                return storage;
            });
        }
    }

    @Override
    public DataObject account() {
        synchronized (accounts) {
            return accounts.byAccount.get(selected());
        }
    }

    @Override
    public Optional<DataObject> account(UUID accountId) {
        synchronized (accounts) {
            checkOwner();
            return Optional.ofNullable(accounts.byAccount.get(Objects.requireNonNull(accountId)));
        }
    }

    @Override
    public Optional<DataObject> accountByPlayer(UUID playerId) {
        synchronized (accounts) {
            checkOwner();
            return Optional.ofNullable(accounts.byPlayer.get(Objects.requireNonNull(playerId)));
        }
    }

    @Override
    public Optional<DatabaseRegistry> storageByAccount(UUID accountId) {
        synchronized (accounts) {
            return account(accountId).map(snapshot -> {
                UUID player = snapshot.get(PLAYER_ID, UUID.class);
                return bound(new Binding(player, accountId, accounts.epochs.get(player)), () -> true);
            });
        }
    }

    @Override
    public Optional<DatabaseRegistry> storageByPlayer(UUID playerId) {
        Binding selected = current(playerId);
        return selected.account == null ? Optional.empty() : Optional.of(bound(selected, () -> true));
    }

    @Override
    public void putAccount(UUID accountId, DataObject account) {
        Objects.requireNonNull(accountId);
        UUID player;
        try {
            if (!accountId.equals(account.get(ACCOUNT_ID, UUID.class))) {
                throw new IllegalArgumentException("账号 UUID 与索引键不一致");
            }
            player = account.get(PLAYER_ID, UUID.class);
        } catch (NoSuchElementException missing) {
            throw new IllegalArgumentException("账号缺少 UUID 字段", missing);
        }
        String key = DatabaseProtocol.packKey(account);
        var notify = new ArrayList<DirtyListeners>(2);
        synchronized (accounts) {
            manage(player);
            DataObject previous = accounts.byAccount.get(accountId);
            if (previous != null && !player.equals(previous.get(PLAYER_ID, UUID.class))) {
                throw new IllegalArgumentException("不能更改账号归属");
            }
            DataObject current = accounts.byPlayer.get(player);
            accounts.changePack(player, accountId, key, notify);
            accounts.byAccount.put(accountId, account);
            // 两个索引共享快照身份。旧账号的延迟更新不能覆盖已切换的玩家索引。
            if (current == previous) {
                if (current == null) accounts.epochs.put(player, 1L);
                accounts.byPlayer.put(player, account);
            }
            accounts.revision.incrementAndGet();
        }
        notify.forEach(DirtyListeners::markDirty);
    }

    @Override
    public void bindAccount(UUID playerId, UUID accountId) {
        var notify = new ArrayList<DirtyListeners>();
        synchronized (accounts) {
            manage(Objects.requireNonNull(playerId));
            DataObject account = accounts.byAccount.get(Objects.requireNonNull(accountId));
            if (account == null || !playerId.equals(account.get(PLAYER_ID, UUID.class))) {
                throw new IllegalArgumentException("该玩家没有此账号");
            }
            if (accounts.byPlayer.get(playerId) == account) return;
            var previous = accounts.playerPacks.remove(playerId);
            if (previous != null) previous.values().forEach(state -> notify.add(state.retire()));
            accounts.epochs.merge(playerId, 1L, Long::sum);
            accounts.byPlayer.put(playerId, account);
            accounts.revision.incrementAndGet();
        }
        notify.forEach(DirtyListeners::markDirty);
    }

    @Override
    public synchronized void init(DataObject data) {
        checkOwner();
        List<Storage> existing;
        synchronized (accounts) {
            accounts.initial = Objects.requireNonNull(data);
            existing = List.copyOf(accounts.stores.values());
        }
        existing.forEach(store -> store.init(data));
    }

    @Override
    public void saveOnRelease() {
        if (binding != null) {
            super.saveOnRelease();
            return;
        }
        List<Storage> existing;
        synchronized (accounts) {
            checkOwner();
            existing = List.copyOf(accounts.stores.values());
        }
        existing.forEach(Storage::save);
    }

    @Override
    protected void closeStorages() {
        List<Storage> existing;
        var notify = new ArrayList<DirtyListeners>();
        synchronized (accounts) {
            existing = List.copyOf(accounts.stores.values());
            accounts.stores.clear();
            accounts.unloaded.clear();
            accounts.replay.clear();
            accounts.byPlayer.clear();
            accounts.byAccount.clear();
            accounts.choices.clear();
            accounts.playerPacks.values().forEach(packs -> packs.values().forEach(state -> notify.add(state.retire())));
            accounts.playerPacks.clear();
            accounts.scriptPacks.values().forEach(state -> notify.add(state.retire()));
            accounts.scriptPacks.clear();
            accounts.epochs.clear();
        }
        notify.forEach(DirtyListeners::markDirty);
        existing.forEach(Storage::close);
    }
}

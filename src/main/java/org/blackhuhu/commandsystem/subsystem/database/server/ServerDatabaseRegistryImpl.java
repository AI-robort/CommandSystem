package org.blackhuhu.commandsystem.subsystem.database.server;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.subsystem.database.DatabasePaths;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.Tag;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.file_source.RootFiles;
import org.blackhuhu.commandsystem.subsystem.database.file_source.PackIndex;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;

/** 每个服务端一张主表。调用入口捕获绑定版本，异步返回时仍使用同一份授权。 */
public final class ServerDatabaseRegistryImpl extends DatabaseRegistryImpl implements ServerDatabaseRegistry {
    record Binding(UUID player, UUID account, long epoch) {}
    record Pack(String key, long version) {
        static final Pack EMPTY = new Pack(null, 0);

        /** 在账号锁外应用，存储根据版本拒绝迟到的更新。 */
        void apply(Storage storage) {
            if (storage != null && version != 0) storage.selectPack(key, version);
        }
    }
    record Projection(Binding binding, Pack pack) {}
    record Index(long revision, Map<UUID, DataObject> accounts, Map<UUID, DataObject> players) {}

    private static final class Accounts {
        final Path cacheDirectory;
        final Map<UUID, DataObject> byAccount = new HashMap<>();
        final Map<UUID, DataObject> byPlayer = new HashMap<>();
        final Map<UUID, Storage> stores = new HashMap<>();
        final Map<UUID, Pack> packs = new HashMap<>();
        // 变更通知也会检查版本，不能在数据源持锁时反向获取账号锁。
        final Map<UUID, Long> epochs = new ConcurrentHashMap<>();
        volatile long revision;
        volatile PackIndex index;
        DataObject initial;

        Accounts(Path cacheDirectory) {
            this.cacheDirectory = Objects.requireNonNull(cacheDirectory);
        }

        Binding current(UUID player) {
            DataObject account = byPlayer.get(player);
            return new Binding(player, account == null ? null : account.get(ACCOUNT_ID, UUID.class),
                    epochs.getOrDefault(player, 0L));
        }

        /** 与账号快照在同一临界区提交，只有实际选包变化才增加版本。 */
        Pack select(UUID account, String key) {
            Pack current = packs.getOrDefault(account, Pack.EMPTY);
            if (Objects.equals(key, current.key)) return current;
            var next = new Pack(key, current.version + 1);
            packs.put(account, next);
            return next;
        }
    }

    private final Accounts accounts;
    private final Binding binding;
    private final boolean storageOnly;
    private final BooleanSupplier connected;

    /** 宿主持有的主表可管理账号，本身不代表任何玩家。 */
    public ServerDatabaseRegistryImpl() {
        this(DatabasePaths.serverCache());
    }

    ServerDatabaseRegistryImpl(Path cacheDirectory) {
        super(true);
        accounts = new Accounts(cacheDirectory);
        binding = null;
        storageOnly = false;
        connected = () -> true;
    }

    private ServerDatabaseRegistryImpl(ServerDatabaseRegistryImpl master, Binding binding, boolean storageOnly,
                                       BooleanSupplier connected) {
        super(master);
        this.accounts = master.accounts;
        this.binding = binding;
        this.storageOnly = storageOnly;
        this.connected = connected;
    }

    /** 宿主从实际会话取玩家 UUID。未选账号时允许首次建号，不能读取存储。 */
    public ServerDatabaseRegistry forPlayer(UUID playerId) {
        return new ServerDatabaseRegistryImpl(this, current(playerId), false, () -> true);
    }

    /** 一份目录服务于所有账号。首次建号之前允许从已验证的连接浏览。 */
    public void installPacks(PackIndex index) {
        checkOwner();
        Map<Storage, Pack> updates = new HashMap<>();
        synchronized (accounts) {
            var old = accounts.index;
            resources.packs(index);
            accounts.index = index;
            // 存档恢复可能早于首次扫描。换代后同名包也不能继续使用旧的传输入口。
            accounts.packs.replaceAll((id, active) -> {
                var key = active.key();
                if (key == null || !index.contains(key) && (old == null || !old.contains(key))) return active;
                var next = new Pack(key, active.version() + 1);
                var storage = accounts.stores.get(id);
                if (storage != null) updates.put(storage, next);
                return next;
            });
        }
        updates.forEach((store, next) -> next.apply(store));
    }

    PackIndex packs() { return accounts.index; }

    /** 仅在真实连接所在的服务端线程调用。先验证清单和绑定，再创建首个账号。 */
    void choose(Binding expected, PackIndex index, String key, DataObject empty) {
        checkOwner();
        if (index == null || index != packs() || !index.contains(key) || !has(ControlPack.KEY, ControlPack.class))
            throw new SecurityException("无效选包");
        var player = expected.player();
        var view = forPlayer(player);
        if (!current(player).equals(expected)) throw new SecurityException("绑定已变化");
        if (expected.account() == null) {
            UUID id = UUID.randomUUID();
            view.putAccount(id, empty.with(PLAYER_ID, player).with(ACCOUNT_ID, id).with(ControlPack.ACCOUNT_FIELD, key));
            view = forPlayer(player);
        } else {
            view.selectControlPack(key);
        }
        var module = view.get(ControlPack.KEY, ControlPack.class).orElseThrow();
        if (module.currentKey().filter(key::equals).isEmpty()) throw new IllegalStateException("选包加载失败");
    }

    Binding current(UUID playerId) {
        checkOwner();
        synchronized (accounts) {
            return accounts.current(Objects.requireNonNull(playerId));
        }
    }

    /** 账号和选包必须取自同一时刻。仅将当前包键和选包版本投影给对应连接。 */
    Projection projection(UUID playerId) {
        checkOwner();
        synchronized (accounts) {
            Binding current = accounts.current(playerId);
            return new Projection(current, accounts.packs.getOrDefault(current.account, Pack.EMPTY));
        }
    }

    private static String packKey(DataObject account) {
        if (!account.values().containsKey(ControlPack.ACCOUNT_FIELD)) return null;
        try {
            return RootFiles.packName(account.getString(ControlPack.ACCOUNT_FIELD));
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    /** 仅供持有主表的宿主按真实玩家检查跨端授权。 */
    public Tag accountTag(UUID playerId) {
        Binding current = current(playerId);
        return current.account == null ? null : new Tag(current.account, current.epoch);
    }

    private ServerDatabaseRegistryImpl bound(Binding selected, BooleanSupplier connected) {
        checkOwner();
        return new ServerDatabaseRegistryImpl(this, selected, true, connected);
    }

    CompletionStage<DataObject> readCommon(Binding selected, BooleanSupplier connected, String key,
                                           DataObject args, DirtyMarkTransfer dirty) {
        return bound(selected, connected).read(key, args, dirty, true);
    }

    long revision() {
        return accounts.revision;
    }

    /** 只在世界保存时复制索引，序列化在账号锁外执行。 */
    Index snapshot() {
        synchronized (accounts) {
            checkOwner();
            return new Index(accounts.revision, Map.copyOf(accounts.byAccount), Map.copyOf(accounts.byPlayer));
        }
    }

    @Override
    protected boolean valid() {
        return super.valid() && connected.getAsBoolean() && (binding == null
                || accounts.epochs.getOrDefault(binding.player, 0L) == binding.epoch);
    }

    private void manage(UUID player) {
        checkAccess();
        if (storageOnly || binding != null && !binding.player.equals(player)) {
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
        Storage store;
        Pack pack;
        synchronized (accounts) {
            UUID id = selected();
            store = accounts.stores.get(id);
            if (store == null) {
                if (!create) return null;
                store = new Storage(accounts.cacheDirectory.resolve(id.toString()), resources);
                if (accounts.initial != null) store.init(accounts.initial);
                accounts.stores.put(id, store);
            }
            pack = accounts.packs.getOrDefault(id, Pack.EMPTY);
        }
        pack.apply(store);
        checkAccess();
        return store;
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
        String key = packKey(account);
        Pack pack = Pack.EMPTY;
        Storage store = null;
        synchronized (accounts) {
            manage(player);
            DataObject previous = accounts.byAccount.get(accountId);
            if (previous != null && !player.equals(previous.get(PLAYER_ID, UUID.class))) {
                throw new IllegalArgumentException("不能更改账号归属");
            }
            DataObject current = accounts.byPlayer.get(player);
            accounts.byAccount.put(accountId, account);
            // 两个索引共享快照身份。旧账号的延迟更新不能覆盖已切换的玩家索引。
            if (current == previous) {
                if (current == null) accounts.epochs.put(player, 1L);
                accounts.byPlayer.put(player, account);
                pack = accounts.select(accountId, key);
                store = accounts.stores.get(accountId);
            }
            accounts.revision++;
        }
        pack.apply(store);
    }

    @Override
    public void selectControlPack(String key) {
        Storage store;
        Pack pack;
        synchronized (accounts) {
            UUID accountId = selected();
            manage(binding.player);
            DataObject current = accounts.byAccount.get(accountId);
            if (current != accounts.byPlayer.get(binding.player)) throw new SecurityException("账号已切换");
            if (key != null && RootFiles.packName(key) == null) {
                throw new IllegalArgumentException("控制包键必须是合法的单个目录名");
            }
            if (key == null ? !current.values().containsKey(ControlPack.ACCOUNT_FIELD) : key.equals(packKey(current))) {
                return;
            }
            DataObject updated = key == null ? current.without(ControlPack.ACCOUNT_FIELD)
                    : current.with(ControlPack.ACCOUNT_FIELD, key);
            accounts.byAccount.put(accountId, updated);
            accounts.byPlayer.put(binding.player, updated);
            accounts.revision++;
            pack = accounts.select(accountId, key);
            store = accounts.stores.get(accountId);
        }
        pack.apply(store);
    }

    @Override
    public void bindAccount(UUID playerId, UUID accountId) {
        Storage previous;
        Storage next;
        Pack oldPack;
        Pack nextPack;
        synchronized (accounts) {
            manage(Objects.requireNonNull(playerId));
            DataObject account = accounts.byAccount.get(Objects.requireNonNull(accountId));
            if (account == null || !playerId.equals(account.get(PLAYER_ID, UUID.class))) {
                throw new IllegalArgumentException("该玩家没有此账号");
            }
            DataObject current = accounts.byPlayer.get(playerId);
            if (current == account) return;
            UUID previousId = current == null ? null : current.get(ACCOUNT_ID, UUID.class);
            previous = accounts.stores.get(previousId);
            oldPack = accounts.select(previousId, null);
            next = accounts.stores.get(accountId);
            nextPack = accounts.select(accountId, packKey(account));
            accounts.epochs.merge(playerId, 1L, Long::sum);
            accounts.byPlayer.put(playerId, account);
            accounts.revision++;
        }
        // 先使旧绑定失效，再在账号锁外通知文件来源，避免回调反向获取账号锁。
        if (previous != null) {
            oldPack.apply(previous);
            previous.removeExpiredWatches();
        }
        nextPack.apply(next);
    }

    @Override
    public void pollFileChanges() {
        checkOwner();
        List<Storage> existing;
        synchronized (accounts) {
            existing = List.copyOf(accounts.stores.values());
        }
        existing.forEach(Storage::pollFileChanges);
    }

    @Override
    protected void initStorages(DataObject data) {
        List<Storage> existing;
        synchronized (accounts) {
            accounts.initial = data;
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
        synchronized (accounts) {
            existing = List.copyOf(accounts.stores.values());
            accounts.stores.clear();
            accounts.packs.clear();
            accounts.byPlayer.clear();
            accounts.byAccount.clear();
            accounts.epochs.clear();
        }
        existing.forEach(Storage::close);
    }
}

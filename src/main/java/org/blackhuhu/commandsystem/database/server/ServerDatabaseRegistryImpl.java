package org.blackhuhu.commandsystem.database.server;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.database.DatabaseProtocol.Tag;
import org.blackhuhu.commandsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.database.identity.DatabaseIdentityImpl;
import org.blackhuhu.commandsystem.util.Side;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

import static org.blackhuhu.commandsystem.util.data_object.DataObject.copyOf;

/** 每个服务端一张主表。调用入口捕获绑定版本，异步返回时仍使用同一份授权。 */
public final class ServerDatabaseRegistryImpl extends DatabaseRegistryImpl implements ServerDatabaseRegistry {
    record Binding(UUID player, UUID account, long epoch) {}
    record Index(long revision, Map<UUID, DataObject> accounts, Map<UUID, DataObject> players) {}

    private static final class Accounts {
        final Map<UUID, DataObject> byAccount = new HashMap<>();
        final Map<UUID, DataObject> byPlayer = new HashMap<>();
        final Map<UUID, Storage> stores = new HashMap<>();
        // 变更通知也会检查版本，不能在数据源持锁时反向获取账号锁。
        final Map<UUID, Long> epochs = new ConcurrentHashMap<>();
        volatile long revision;
        DataObject initial;

        Binding current(UUID player, DataCodecRegistry objects) {
            DataObject account = byPlayer.get(player);
            return new Binding(player, account == null ? null : account.get(ACCOUNT_ID).orElseThrow().toJava(UUID.class),
                    epochs.getOrDefault(player, 0L));
        }
    }

    private final Accounts accounts;
    private final Binding binding;
    private final boolean storageOnly;
    private final BooleanSupplier connected;
    private final Object session;

    /** 宿主持有的主表可管理账号，本身不代表任何玩家。 */
    public ServerDatabaseRegistryImpl() {
        this(defaultCodec());
    }

    ServerDatabaseRegistryImpl(DataCodecRegistry objects) {
        super(true, objects);
        accounts = new Accounts();
        binding = null;
        storageOnly = false;
        connected = () -> true;
        session = accounts;
    }

    private ServerDatabaseRegistryImpl(ServerDatabaseRegistryImpl master, Binding binding, boolean storageOnly,
                                       BooleanSupplier connected, Object session) {
        super(master);
        this.accounts = master.accounts;
        this.binding = binding;
        this.storageOnly = storageOnly;
        this.connected = connected;
        this.session = session;
    }

    /** 宿主从实际会话取玩家 UUID。未选账号时允许首次建号，不能读取存储。 */
    public ServerDatabaseRegistry forPlayer(UUID playerId) {
        return new ServerDatabaseRegistryImpl(this, current(playerId), false, () -> true, accounts);
    }

    /** 指令来源捕获原连接，切号或断开后旧视图不可续用。 */
    public ServerDatabaseRegistryImpl forConnection(UUID playerId, BooleanSupplier connected) {
        return forConnection(playerId, connected, new Object());
    }

    public ServerDatabaseRegistryImpl forConnection(UUID playerId, BooleanSupplier connected, Object session) {
        return new ServerDatabaseRegistryImpl(this, current(playerId), false, Objects.requireNonNull(connected),
                Objects.requireNonNull(session));
    }

    @Override protected DatabaseIdentityImpl bindingIdentity() {
        if (binding == null || storageOnly) throw new SecurityException("管理入口不能代玩家领取身份证");
        return issueIdentity(session, Side.SERVER, binding.player, binding.account, this::bindingLive);
    }

    public boolean boundTo(ServerDatabaseRegistryImpl master) {
        return binding != null && !storageOnly && accounts == master.accounts;
    }

    public UUID boundPlayerId() { return binding.player; }
    public UUID boundAccountId() { return binding.account; }
    public boolean bindingLive() { return binding != null && valid(); }

    Binding current(UUID playerId) {
        checkOwner();
        synchronized (accounts) {
            return accounts.current(Objects.requireNonNull(playerId), objects);
        }
    }

    /** 仅供持有主表的宿主按真实玩家检查跨端授权。 */
    public Tag accountTag(UUID playerId) {
        Binding current = current(playerId);
        return current.account == null ? null : new Tag(current.account, current.epoch);
    }

    private ServerDatabaseRegistryImpl bound(Binding selected, BooleanSupplier connected) {
        checkOwner();
        return new ServerDatabaseRegistryImpl(this, selected, true, connected, accounts);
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
        synchronized (accounts) {
            UUID id = selected();
            store = accounts.stores.get(id);
            if (store == null) {
                if (!create) return null;
                store = newStorage();
                if (accounts.initial != null) store.init(accounts.initial);
                accounts.stores.put(id, store);
            }
        }
        checkAccess();
        return store;
    }

    @Override
    public DataObject account() {
        synchronized (accounts) {
            return copyOf(accounts.byAccount.get(selected()));
        }
    }

    @Override
    public Optional<DataObject> account(UUID accountId) {
        synchronized (accounts) {
            checkOwner();
            return Optional.ofNullable(accounts.byAccount.get(Objects.requireNonNull(accountId))).map(item -> copyOf(item));
        }
    }

    @Override
    public Optional<DataObject> accountByPlayer(UUID playerId) {
        synchronized (accounts) {
            checkOwner();
            return Optional.ofNullable(accounts.byPlayer.get(Objects.requireNonNull(playerId))).map(item -> copyOf(item));
        }
    }

    @Override
    public Optional<DatabaseRegistry> storageByAccount(UUID accountId) {
        synchronized (accounts) {
            return account(accountId).map(snapshot -> {
                UUID player = snapshot.get(PLAYER_ID).orElseThrow().toJava(UUID.class);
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
        if (!(account instanceof org.blackhuhu.commandsystem.util.data_object.DataObject))
            throw new IllegalArgumentException("账号需要受管的数据对象");
        account = copyOf(account);
        UUID player;
        try {
            if (!accountId.equals(account.get(ACCOUNT_ID).orElseThrow().toJava(UUID.class))) {
                throw new IllegalArgumentException("账号 UUID 与索引键不一致");
            }
            player = account.get(PLAYER_ID).orElseThrow().toJava(UUID.class);
        } catch (NoSuchElementException missing) {
            throw new IllegalArgumentException("账号缺少 UUID 字段", missing);
        }
        synchronized (accounts) {
            manage(player);
            DataObject previous = accounts.byAccount.get(accountId);
            if (previous != null && !player.equals(previous.get(PLAYER_ID).orElseThrow().toJava(UUID.class))) {
                throw new IllegalArgumentException("不能更改账号归属");
            }
            DataObject current = accounts.byPlayer.get(player);
            accounts.byAccount.put(accountId, account);
            // 两个索引共享快照身份。旧账号的延迟更新不能覆盖已切换的玩家索引。
            if (current == previous) {
                if (current == null) accounts.epochs.put(player, 1L);
                accounts.byPlayer.put(player, account);
            }
            accounts.revision++;
        }
    }

    @Override
    public void bindAccount(UUID playerId, UUID accountId) {
        synchronized (accounts) {
            manage(Objects.requireNonNull(playerId));
            DataObject account = accounts.byAccount.get(Objects.requireNonNull(accountId));
            if (account == null || !playerId.equals(account.get(PLAYER_ID).orElseThrow().toJava(UUID.class))) {
                throw new IllegalArgumentException("该玩家没有此账号");
            }
            DataObject current = accounts.byPlayer.get(playerId);
            if (current == account) return;
            accounts.epochs.merge(playerId, 1L, Long::sum);
            accounts.byPlayer.put(playerId, account);
            accounts.revision++;
        }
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
            accounts.byPlayer.clear();
            accounts.byAccount.clear();
            accounts.epochs.clear();
        }
        existing.forEach(Storage::close);
    }
}

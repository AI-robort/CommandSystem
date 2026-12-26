package org.blackhuhu.commandsystem.database.table;

import org.blackhuhu.commandsystem.api.database.bridge.BridgeFactory;
import org.blackhuhu.commandsystem.api.database.annotation.RegisterDataHandle.Caller;
import org.blackhuhu.commandsystem.api.database.registry.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.PermissionBridge;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.file_watch.FileWatchService;
import org.blackhuhu.commandsystem.database.bridge.BridgeBuilder;
import org.blackhuhu.commandsystem.database.bridge.ChangeSignal;
import org.blackhuhu.commandsystem.database.bridge.GuardedBridge;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.database.registry.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.control_pack.ControlPackHandle.Approval;
import org.blackhuhu.commandsystem.util.Side;
import org.jetbrains.annotations.ApiStatus;

import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 一个账号共享一份表状态。签发视图固定玩家绑定，调用视图进一步限制到目标分支和本次事务。 */
@ApiStatus.Internal
public final class AccountTable implements DataTable {
    final TableState state;
    private final AccountBinding binding;
    private final Operation operation;

    public AccountTable(DatabaseRegistryImpl registry, UUID account, boolean system, Map<List<String>, NodeSnapshot> initial,
                        Runnable changed, Supplier<FileWatchService> watcher) {
        state = new TableState(registry, account, system, initial, changed, watcher);
        binding = state.lifetime;
        operation = null;
    }

    private AccountTable(AccountTable owner, AccountBinding binding, Operation operation) {
        this.state = owner.state;
        this.binding = binding;
        this.operation = operation;
    }

    public AccountTable bind() {
        return bind(null);
    }

    public AccountTable bind(UUID player) {
        requireOwner();
        return new AccountTable(this, new AccountBinding(player), null);
    }

    /** 只取签发时核验的玩家。账号 UUID 不代表玩家，未绑定的普通账号没有指令身份。 */
    public CallIdentity commandIdentity() {
        requireIssuer();
        if (state.system && binding == state.lifetime) return new CallIdentity.SystemIdentity() {};
        UUID player = binding.player;
        return player == null ? null : (CallIdentity.PlayerIdentity) () -> player;
    }

    /** 先在原表上撤销资格。回调由管理器退出绑定锁后执行。 */
    public Runnable revoke() {
        if (binding == state.lifetime || operation != null) throw new IllegalStateException("只能撤销玩家绑定");
        synchronized (state) { return binding.revoke(); }
    }

    public boolean valid() {
        return state.lifetime.live && binding.live && (operation == null || operation.valid());
    }

    private void require() {
        if (!valid()) throw new IllegalStateException("账号表或本次授权已失效");
    }

    private void requireOwner() {
        if (operation != null || binding != state.lifetime) throw new IllegalStateException("需要账号表管理权限");
        require();
    }

    private void requireIssuer() {
        require();
        if (state.stopping) throw new IllegalStateException("账号表已停止接收调用");
        if (operation != null) throw new IllegalStateException("调用视图不能再次签发句柄");
    }

    @Override public UUID getAccount() { require(); return state.account; }
    /** 客户端的本地表也没有账号 UUID，但仍持有自己的动态数据。 */
    public boolean publicOnly() { return state.publicOnly; }

    /** 身份来自选表时建立的签发视图。客户端固定 player 表没有服务端账号 UUID。 */
    public boolean allows(Caller caller) {
        requireIssuer();
        return switch (caller) {
            case BOTH -> true;
            case SYSTEM -> state.system && binding == state.lifetime;
            case PLAYER -> !state.system && (binding.player != null || state.registry.side() == Side.CLIENT);
        };
    }

    /** 客户端仅在构造跨端声明时使用未签名的 player 表，本地玩家句柄没有换绑操作。 */
    public boolean canRequestBindingChange() {
        requireIssuer();
        if (state.system) return false;
        return state.account != null || publicOnly() ? binding.player != null : binding == state.lifetime;
    }

    /** 私有读取没有可用账号时只订阅当前绑定，不装载对应存储或创建节点。 */
    public DataHandle emptyRead() {
        requireIssuer();
        if (!publicOnly()) throw new IllegalStateException("仅限未绑定的服务端玩家");
        return handle(Map.of("read", GuardedBridge.empty(this)));
    }

    /** 扩展的读取桥在运行中才发现需要私有节点时，由权限包装返回空结果。 */
    public static final class AccountRequired extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private AccountRequired() { super("当前玩家尚未绑定账号", null, false, false); }
    }
    @Override public FileRegistry fileRegistry() { requireIssuer(); return state.registry.fileRegistry(); }

    @Override public void init(DataObject input) {
        requireOwner();
        Objects.requireNonNull(input).values().forEach((key, value) ->
                update(key, value.toJava(DataObject.class)).toCompletableFuture().join());
    }

    @Override public boolean has(String key, Class<?> type, Class<?>... required) {
        if (!type.isInterface()) throw new IllegalArgumentException("需要接口类型");
        for (var additional : required)
            if (!additional.isInterface()) throw new IllegalArgumentException("需要接口类型");
        var entry = state.registry.storages().get(path(key));
        return entry != null && type.isAssignableFrom(entry.type())
                && Arrays.stream(required).allMatch(contract -> contract.isAssignableFrom(entry.type()));
    }

    private List<String> path(String key) {
        require();
        if (operation == null) return TableState.child(List.of(), key);
        var bound = operation.slot.path;
        if (!bound.getFirst().equals(key) && !bound.getLast().equals(key))
            throw new IllegalArgumentException("数据桥不能跨分支访问");
        return bound;
    }

    @Override public CompletionStage<DataStorage> getDataStorage(String key) {
        try {
            var path = path(key);
            if (operation != null) return CompletableFuture.completedStage(operation.storage());
            return state.load(path).thenApply(storage -> { require(); return storage; }).minimalCompletionStage();
        } catch (RuntimeException failure) {
            return CompletableFuture.failedStage(failure);
        }
    }

    @Override public CompletionStage<DataNode> getDataNode(String key) {
        try {
            var path = path(key);
            if (publicOnly()) return CompletableFuture.failedStage(new AccountRequired());
            if (operation != null) return CompletableFuture.completedStage(operation.node());
            return getDataStorage(key).thenApply(storage -> {
                synchronized (state) {
                    require();
                    var slot = state.slots.get(path);
                    if (slot == null || slot.storage != storage) throw new IllegalStateException("分支已释放");
                    return new AccountNode(state, slot, null, this::valid);
                }
            });
        } catch (RuntimeException failure) {
            return CompletableFuture.failedStage(failure);
        }
    }

    @Override public List<DataStorage> getInstance() {
        require();
        if (operation != null) return List.of(operation.storage());
        synchronized (state) {
            return state.slots.values().stream().map(slot -> slot.storage).filter(Objects::nonNull).toList();
        }
    }

    @Override public boolean owns(DataNode node) {
        return valid() && node instanceof AccountNode value && value.state == state && value.live()
                && (operation == null || TableState.under(value.slot.path, operation.slot.path));
    }

    @Override public boolean release(String key) { return release(key, new String[0]); }

    @Override public boolean release(String root, String... children) {
        requireOwner();
        var target = path(root);
        for (String key : children) target = TableState.child(target, key);
        return state.release(target);
    }

    @Override public void saveOnRelease() {
        requireOwner();
        state.changed.run();
    }

    @Override public CompletionStage<Void> update(String key, DataObject data) {
        requireOwner();
        return state.update(path(key), data, binding);
    }

    @Override public void markDirty(String key) {
        if (publicOnly()) throw new AccountRequired();
        var target = path(key);
        if (operation != null) {
            operation.edit.touch(target);
            return;
        }
        Runnable notify;
        synchronized (state) { notify = state.advance(List.of(target)); }
        notify.run();
    }

    @Override public void markSharedDirty(String key) {
        if (publicOnly()) throw new AccountRequired();
        var target = path(key);
        if (operation != null) operation.notifyShared = true;
        else state.registry.changes(target).markDirty();
    }

    public ChangeSignal sharedSignal(List<String> path) {
        requireIssuer();
        return state.registry.changes(path).readers();
    }

    @Override public <T extends DataStorage> BridgeFactory<T> bridges(String key, Class<T> type) {
        requireIssuer();
        return new BridgeBuilder<>(this, path(key), type);
    }

    @Override public DataHandle handle(Map<String, ? extends PermissionBridge> bridges) {
        requireIssuer();
        var granted = new LinkedHashMap<String, PermissionBridge>();
        bridges.forEach((key, bridge) -> {
            if (key == null || key.isBlank()) throw new IllegalArgumentException("空的桥操作键");
            if (bridge instanceof GuardedBridge<?> guarded && guarded.grantedBy(this)) granted.put(key, bridge);
        });
        return IssuedHandle.of(granted);
    }

    public DatabaseRegistry.Storage declaration(List<String> path) {
        requireIssuer();
        return state.registry.storages().get(path);
    }

    public FileWatchService watcher() { requireIssuer(); return state.watcher.get(); }

    /** 仅签发视图可沿当前绑定申请另一个本端句柄，不切换玩家或提升为系统身份。 */
    public DataHandle issueLocal(String key, DataObject request) {
        requireIssuer();
        return IssuedHandle.issue(state.registry, this, key, request, false);
    }

    /** 只有本端真实玩家的签发视图可以沿当前连接向服务端申请句柄。 */
    public DataHandle issueRemote(String key, DataObject request) {
        requireIssuer();
        if (state.system || state.account != null || binding.player == null) return IssuedHandle.reject("FORBIDDEN");
        var result = state.registry.remote().getHandle(key, request);
        return valid() ? result : IssuedHandle.reject("REAPPLY");
    }

    /** 交付本端对象时只带走本次分支和账号绑定的有效性，不延长事务或账号表的寿命。 */
    public BooleanSupplier access() {
        require();
        if (operation == null) throw new IllegalStateException("需要当前调用");
        var owner = new WeakReference<>(state);
        var branch = new WeakReference<>(operation.slot);
        var signed = binding;
        return () -> {
            var current = owner.get();
            var slot = branch.get();
            if (current == null || slot == null) return false;
            synchronized (current) {
                return signed.live && current.lifetime.live && current.slots.get(slot.path) == slot;
            }
        };
    }

    /** 本端运行对象需要与本次签发一起发布。回调在提交或撤销后、交付结果前执行一次。 */
    public void afterCall(Consumer<Boolean> action) {
        require();
        if (operation == null || operation.finish != null) throw new IllegalStateException("需要未登记回调的当前调用");
        operation.finish = Objects.requireNonNull(action);
    }

    /** 换绑回执只跟随本次请求。业务输入无法设置连接、桥戳和序号。 */
    public record ConnectionChange(BooleanSupplier live, Runnable confirm) {}

    /** 必须先完成旧表的只读校验，再由管理器在原绑定仍有效时创建新账号。 */
    public void prepareSelection(Approval approval) {
        require();
        if (operation == null || operation.selection != null || binding.player == null || state.system
                || !operation.slot.path.equals(AccountPack.PATH) || state.account == null && !state.publicOnly)
            throw new IllegalStateException("需要服务端玩家的选包授权");
        operation.selection = Objects.requireNonNull(approval);
    }

    public ChangeSignal watch(List<String> path, DirtyMarkTransfer dirty) {
        requireIssuer();
        binding.watch(dirty);
        if (binding != state.lifetime) state.lifetime.watch(dirty);
        return state.signal(path);
    }

    public CompletionStage<DataStorage> prepare(List<String> path) {
        requireIssuer();
        return path.size() == 1 ? getDataStorage(path.getFirst()) : state.load(path).minimalCompletionStage();
    }

    public CompletionStage<Operation> acquire(List<String> path, BooleanSupplier allowed, boolean writable) {
        requireIssuer();
        return state.acquire(path).thenApply(slot -> new Operation(slot, allowed, writable));
    }

    /** 占用直到实际业务阶段完成，取消外部等待不会提前释放。 */
    public final class Operation implements AutoCloseable {
        private final TableState.Slot slot;
        private final BooleanSupplier allowed;
        private final TableEdit edit;
        private final AccountTable view;
        private volatile boolean done;
        private volatile boolean notifyShared;
        private Consumer<Boolean> finish;
        private Approval selection;
        private boolean committed;

        private Operation(TableState.Slot slot, BooleanSupplier allowed, boolean writable) {
            this.slot = slot;
            this.allowed = allowed;
            this.edit = new TableEdit(state, this::valid, writable && !state.publicOnly);
            this.view = new AccountTable(AccountTable.this, binding, this);
        }

        private boolean valid() { return !done && binding.live && state.lifetime.live; }
        public DataStorage storage() { return slot.storage; }
        public DataTable table() { return view; }
        public DataNode node() {
            if (state.publicOnly) throw new AccountRequired();
            return new AccountNode(state, slot, edit, this::valid);
        }
        public void enableWrites() {
            if (!valid() || !allowed.getAsBoolean()) throw new IllegalStateException("写入授权已失效");
            edit.enableWrites();
        }
        public boolean modified() { synchronized (state) { return edit.modified() || notifyShared; } }
        public Approval selection() { return selection; }
        public void commit() {
            if (selection != null && modified()) throw new IllegalStateException("换绑不能修改原表");
            if (!valid() || !allowed.getAsBoolean()) throw new IllegalStateException("提交授权已失效");
            edit.commit();
            committed = true;
            if (notifyShared) state.registry.changes(slot.path).markDirty();
        }
        @Override public void close() {
            done = true;
            edit.discard();
            try {
                if (finish != null) finish.accept(committed);
            } finally {
                state.finish(slot);
            }
        }
    }

    public Map<List<String>, NodeSnapshot> snapshots() {
        if (binding != state.lifetime || operation != null) throw new IllegalStateException("需要账号表管理权限");
        return state.snapshots();
    }

    public CompletionStage<Runnable> prepareStart(List<String> path) {
        requireOwner();
        return state.load(path).thenApply(storage -> {
            var node = new AccountNode(state, state.slot(path), null, this::valid);
            return () -> {
                if (state.stopping || !owns(node)) return;
                TableEdit.initialize(state, node.slot, this::valid, storage::start);
            };
        });
    }

    public void close() { freeze(); }

    Map<List<String>, NodeSnapshot> freeze() {
        if (operation != null || binding != state.lifetime) throw new IllegalStateException("需要账号表管理权限");
        Runnable notify;
        Map<List<String>, NodeSnapshot> snapshots;
        synchronized (state) {
            if (!state.lifetime.live) return Map.of();
            state.stopping = true;
            snapshots = state.snapshots();
            notify = state.lifetime.revoke();
            state.slots.clear();
        }
        notify.run();
        return snapshots;
    }
}

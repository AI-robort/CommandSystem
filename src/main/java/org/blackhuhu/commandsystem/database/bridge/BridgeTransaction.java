package org.blackhuhu.commandsystem.database.bridge;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.bridge.DataHandle;
import org.blackhuhu.commandsystem.api.database.bridge.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.database.identity.DatabaseIdentity;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.database.identity.DatabaseIdentityImpl;
import org.blackhuhu.commandsystem.util.data_object.DataObjectContents;

import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;

/** 桥操作共用的数据视图。线程局部变量只路由同步操作，身份来自显式传入的数据库身份证。 */
public final class BridgeTransaction implements DataHandle.Access {
    private static final ThreadLocal<BridgeTransaction> ACTIVE = new ThreadLocal<>();

    private static final class Row {
        final DataObject original;
        final Stamp version;
        final DataObject base;
        DataObject next;

        Row(BridgeValue cell, Row previous) {
            original = previous == null ? cell.committed() : previous.original;
            version = previous == null ? original.stamp() : previous.version;
            base = previous == null ? DataObjectContents.readOnly(original) : previous.value();
        }
        DataObject value() { return next == null ? base : next; }
    }

    private final BridgeTransaction parent;
    private final DatabaseRegistryImpl database;
    final DatabaseIdentityImpl identity;
    private final BooleanSupplier live;
    private final boolean independent;
    final boolean readOnly;
    private final Map<BridgeValue, Row> rows = new LinkedHashMap<>();
    private final List<Runnable> checks = new ArrayList<>();
    private final List<Runnable> success = new ArrayList<>();
    private final List<Runnable> rollback = new ArrayList<>();
    private final List<DataHandle> opened = new ArrayList<>();
    private Set<BridgeValue> siblingsRead;
    private Set<BridgeValue> siblingsWritten;
    private boolean sealed;
    boolean calling, watching, issuing, targetDenied, rejected;

    public BridgeTransaction(BridgeTransaction parent, DatabaseRegistryImpl database, DatabaseIdentityImpl identity,
                             BooleanSupplier live, boolean readOnly) {
        if (parent != null && (parent != ACTIVE.get() || identity != parent.identity || parent.readOnly && !readOnly))
            throw new IllegalStateException("子事务不能更换身份或扩大访问范围");
        this.parent = parent;
        this.database = database;
        this.identity = identity;
        this.live = live;
        this.readOnly = readOnly;
        independent = false;
    }

    private BridgeTransaction(DatabaseIdentityImpl identity) {
        this.identity = identity;
        live = identity::live;
        parent = null;
        database = null;
        independent = true;
        readOnly = false;
    }

    /** 直接使用注册表的内部函数也只能取得当前作用域内的身份证。 */
    public static DatabaseIdentityImpl identityFor(DatabaseIdentityImpl binding) {
        var current = ACTIVE.get();
        if (current == null) return binding;
        current.check();
        if (!binding.sameBinding(current.identity)) throw new SecurityException("不能更换数据访问身份");
        return current.identity;
    }

    /** 没有外层事务时，独立读取已发布的数据，成功后再启用本次监听。 */
    public static <T> T access(DatabaseIdentityImpl card, Function<BridgeTransaction, T> operation) {
        var active = ACTIVE.get();
        if (active != null) {
            active.check();
            if (!card.allows(active.identity)) throw new SecurityException("身份证与当前调用不符");
            return operation.apply(active);
        }
        if (!card.live()) throw new SecurityException("身份证已失效");
        var read = new BridgeTransaction(card);
        try {
            T result = read.within(() -> operation.apply(read));
            if (read.rejected) throw new IllegalStateException("数据访问已失败");
            read.validate();
            read.sealed = true;
            read.success.forEach(BridgeTransaction::notifySafely);
            return result;
        } catch (RuntimeException | Error failure) {
            read.discard();
            throw failure;
        }
    }

    public <T> T within(Supplier<T> action) {
        var previous = ACTIVE.get();
        ACTIVE.set(this);
        try { return action.get(); }
        finally {
            if (previous == null) ACTIVE.remove();
            else ACTIVE.set(previous);
        }
    }

    public void check() {
        if (issuing || calling || rejected || sealed || ACTIVE.get() != this)
            throw new IllegalStateException("当前数据访问已暂停或结束");
        if (!live.getAsBoolean()) throw new SecurityException("原绑定已失效");
    }

    static BridgeTransaction activeBridge() {
        var active = ACTIVE.get();
        if (active == null || !active.calling || active.sealed || active.rejected)
            throw new IllegalStateException("数据项仅在桥调用内可用");
        if (!active.live.getAsBoolean()) throw new SecurityException("原绑定已失效");
        return active;
    }

    @Override public DataHandle open(DatabaseIdentity card, String key, DataObject request) {
        check();
        if (database == null || identity == null || card != identity)
            throw new SecurityException("需要本次调用的身份证");
        return database.open(card, key, request);
    }

    public DataHandle issue(DataObject request, Module storage, RegisterDataHandle.Factory<Module> factory,
                            BooleanSupplier valid) {
        check();
        try {
            DataHandle handle = BoundHandle.create(this, DataObjectContents.readOnly(request), storage, factory, valid);
            opened.add(handle);
            rollback.add(handle::close);
            return handle;
        } catch (SecurityException denied) {
            targetDenied = true;
            throw denied;
        }
    }

    public boolean targetDenied() { return targetDenied; }
    public boolean rejected() { return rejected; }
    public void reject() { rejected = true; }
    public List<DataHandle> opened() { return List.copyOf(opened); }
    public List<Runnable> permissions() { return List.copyOf(checks); }

    void verify(Runnable check) {
        if (!independent) checks.add(check);
    }

    void onFinish(Runnable activate, Runnable cancel) {
        success.add(activate);
        rollback.add(cancel);
    }

    private Row find(BridgeValue cell) {
        Row local = rows.get(cell);
        return local == null && parent != null ? parent.find(cell) : local;
    }

    DataObject read(BridgeValue value) {
        return rows.computeIfAbsent(value, cell -> new Row(cell, parent == null ? null : parent.find(cell))).value();
    }

    void stage(BridgeValue cell, DataObject value) {
        if (independent) throw new IllegalStateException("独立读取不能修改数据");
        if (readOnly || watching) {
            rejected = true;
            throw new SecurityException("监听不能产生修改");
        }
        read(cell);
        rows.get(cell).next = value;
    }

    public void startBranches() {
        siblingsRead = new HashSet<>();
        siblingsWritten = new HashSet<>();
    }

    public void endBranches() {
        siblingsRead = null;
        siblingsWritten = null;
    }

    public void absorb(BridgeTransaction child) {
        if (sealed || child.sealed || child.parent != this || child.rejected)
            throw new IllegalStateException("无效的子事务");
        child.sealed = true;
        for (var item : child.rows.entrySet()) {
            var key = item.getKey();
            var row = item.getValue();
            if (siblingsRead != null) {
                if (siblingsWritten.contains(key) || row.next != null && siblingsRead.contains(key))
                    throw new ConcurrentModificationException("并行分支访问冲突");
                siblingsRead.add(key);
                if (row.next != null) siblingsWritten.add(key);
            }
            var previous = rows.putIfAbsent(key, row);
            if (previous != null && row.next != null) previous.next = row.next;
        }
        checks.addAll(child.checks);
        success.addAll(child.success);
        rollback.addAll(child.rollback);
        opened.addAll(child.opened);
    }

    public boolean hasWork() {
        return !rows.isEmpty() || !checks.isEmpty() || !rollback.isEmpty();
    }

    private void validate() {
        if (!live.getAsBoolean()) throw new SecurityException("原绑定已失效");
        checks.forEach(Runnable::run);
        rows.forEach((cell, row) -> {
            if (cell.committed() != row.original || !row.version.same(row.original.stamp()))
                throw new ConcurrentModificationException("数据项版本冲突");
        });
    }

    public void discard() {
        sealed = true;
        rollback.reversed().forEach(Runnable::run);
    }

    /** 只安装已暂存的结果。发布版本后再交付监听和变更通知。 */
    public void commit(Runnable advanceVersion) throws Exception {
        if (parent != null || sealed || rejected) throw new IllegalStateException("不能提交当前事务");
        sealed = true;
        try {
            validate();
        } catch (SecurityException | ConcurrentModificationException refused) {
            throw refused;
        } catch (RuntimeException invalid) {
            throw new SecurityException("目标已无法重新授权", invalid);
        }
        var attempted = new ArrayList<BridgeValue>();
        try {
            rows.forEach((cell, row) -> {
                if (row.next != null) {
                    attempted.add(cell);
                    cell.apply(row.next);
                }
            });
        } catch (RuntimeException | Error fault) {
            for (var cell : attempted.reversed()) {
                try { cell.apply(rows.get(cell).original); }
                catch (RuntimeException | Error failed) { fault.addSuppressed(failed); }
            }
            throw new Exception("数据发布失败", fault);
        }
        if (!attempted.isEmpty()) advanceVersion.run();
        success.forEach(BridgeTransaction::notifySafely);
        for (var cell : attempted) notifySafely(cell::notifyChange);
    }

    private static void notifySafely(Runnable action) {
        try { action.run(); }
        catch (RuntimeException ex) {
            System.getLogger(BridgeTransaction.class.getName()).log(System.Logger.Level.WARNING, "提交后通知失败", ex);
        }
    }
}

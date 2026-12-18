package org.blackhuhu.commandsystem.database.bridge;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.bridge.DataBridge;
import org.blackhuhu.commandsystem.api.database.bridge.DataHandle;
import org.blackhuhu.commandsystem.api.database.bridge.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.database.identity.DatabaseIdentityImpl;
import org.blackhuhu.commandsystem.util.data_object.DataObjectContents;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;

import java.util.*;
import java.util.function.BooleanSupplier;

/** 签发方法决定每个键的权限。外部只能取得再次经过来源和范围校验的桥。 */
final class BoundHandle implements DataHandle {
    private record Grant(DataObject scope, DataBridge.Watch method, boolean watchable) {}

    private static final class Bindings implements Builder {
        final Map<String, Grant> grants = new LinkedHashMap<>();
        private final Issuer issuer;
        private BoundHandle product;
        private boolean finished;

        Bindings(Issuer issuer) { this.issuer = issuer; }

        private void check() {
            if (finished || product != null) throw new IllegalStateException("签发已结束");
        }

        @Override public Builder bind(String key, DataObject scope, DataBridge bridge) {
            Objects.requireNonNull(bridge);
            return add(key, scope, (data, dirty) -> bridge.call(data), false);
        }

        @Override public Builder bind(String key, DataObject scope, DataBridge.Watch bridge) {
            return add(key, scope, Objects.requireNonNull(bridge), true);
        }

        private Builder add(String key, DataObject scope, DataBridge.Watch bridge, boolean watchable) {
            check();
            var frozen = DataObjectContents.readOnly(scope);
            if (DataObjectContents.hasLocal(frozen)) throw new IllegalArgumentException("授权范围不能包含本地引用");
            if (key.isBlank() || grants.putIfAbsent(key, new Grant(frozen, bridge, watchable)) != null)
                throw new IllegalArgumentException("桥键为空或重复 " + key);
            return this;
        }

        @Override public DataHandle build() {
            check();
            if (grants.isEmpty()) throw new SecurityException("没有获准的目标");
            return product = new BoundHandle(issuer, grants);
        }
    }

    private record Issuer(DatabaseIdentityImpl identity, DataObject request, Module storage,
                          RegisterDataHandle.Factory<Module> method, BooleanSupplier valid) {
        boolean live() { return identity.live() && valid.getAsBoolean(); }

        BoundHandle issue(BridgeTransaction view) {
            view.check();
            if (!live()) throw new SecurityException("签发来源已失效");
            var builder = new Bindings(this);
            view.issuing = true;
            try {
                var result = method.open(storage, identity, request, builder);
                if (result == null || result != builder.product || builder.product.isClosed())
                    throw new SecurityException("签发方法未返回本次授权的句柄");
                return builder.product;
            } catch (RuntimeException | Error failure) {
                if (builder.product != null) builder.product.close();
                throw failure;
            } finally {
                builder.finished = true;
                view.issuing = false;
            }
        }

        void verify(String key, DataObject scope, boolean watchable) {
            var latest = BridgeTransaction.access(identity, view -> issue(view).grants.get(key));
            if (latest == null || watchable != latest.watchable || !contains(latest.scope, scope))
                throw new SecurityException("提交前授权范围发生变化");
        }
    }

    static BoundHandle create(BridgeTransaction view, DataObject request, Module storage,
                              RegisterDataHandle.Factory<Module> method, BooleanSupplier valid) {
        return new Issuer(view.identity, request, storage, method, valid).issue(view);
    }

    private volatile Issuer issuer;
    private final Map<String, Grant> grants;
    private final Map<DirtyMarkTransfer, List<Watch>> listeners = new WeakHashMap<>();
    private volatile boolean closed;

    private BoundHandle(Issuer issuer, Map<String, Grant> grants) {
        this.issuer = issuer;
        this.grants = grants;
    }

    // 只接受能证明为旧范围子集的变化。对象内不认识的结构变化直接撤销。
    private static boolean contains(DataObject outer, DataObject inner) {
        if (DataObjectContents.same(outer, inner)) return true;
        if (!outer.values().keySet().equals(inner.values().keySet())) return false;
        for (var field : inner.values().entrySet()) {
            if (!(outer.values().get(field.getKey()) instanceof DataValue a)
                    || !(field.getValue() instanceof DataValue b)) return false;
            if (a.equals(b)) continue;
            if (!DataTypes.LIST.equals(a.type()) || !DataTypes.LIST.equals(b.type())) return false;
            var codec = DataObjectContents.codecOf(outer).orElseThrow().registry();
            List<?> values = codec.toJava(a, List.class);
            List<?> subset = codec.toJava(b, List.class);
            if (subset.isEmpty() || !new HashSet<>(values).containsAll(subset)) return false;
        }
        return true;
    }

    private Issuer authority() {
        var proof = issuer;
        if (proof == null || isClosed()) throw new IllegalStateException("数据句柄已关闭");
        return proof;
    }

    private void refresh(BridgeTransaction view) {
        Map<String, Grant> fresh;
        try {
            fresh = authority().issue(view).grants;
        } catch (SecurityException denied) {
            Set<String> keys;
            synchronized (this) { keys = Set.copyOf(grants.keySet()); }
            revoke(keys);
            close();
            throw denied;
        }
        var changed = new HashSet<String>();
        synchronized (this) {
            if (closed) throw new IllegalStateException("句柄已关闭");
            for (var it = grants.entrySet().iterator(); it.hasNext();) {
                var entry = it.next();
                Grant current = entry.getValue(), next = fresh.get(entry.getKey());
                if (next != null && next.watchable == current.watchable) {
                    if (DataObjectContents.same(current.scope, next.scope)) continue;
                    if (contains(current.scope, next.scope)) {
                        entry.setValue(next);
                        changed.add(entry.getKey());
                        continue;
                    }
                    if (contains(next.scope, current.scope)) continue;
                }
                changed.add(entry.getKey());
                it.remove();
            }
        }
        if (!changed.isEmpty()) revoke(changed);
        synchronized (this) {
            if (grants.isEmpty()) {
                close();
                throw new SecurityException("授权目标已全部撤销");
            }
        }
    }

    private void revoke(Set<String> changed) {
        var notify = new ArrayList<DirtyMarkTransfer>();
        synchronized (this) {
            listeners.forEach((mark, entries) -> {
                if (mark != null && entries.removeIf(w -> {
                    if (!changed.contains(w.key)) return false;
                    w.removed = true;
                    return true;
                })) notify.add(mark);
            });
        }
        notify.forEach(DirtyMarkTransfer::markDirty);
    }

    @Override public Map<String, DataBridge> bridges() {
        return BridgeTransaction.access(authority().identity, view -> {
            refresh(view);
            var result = new LinkedHashMap<String, DataBridge>();
            synchronized (this) {
                grants.keySet().forEach(key -> result.put(key, data -> call(key, data)));
            }
            return Collections.unmodifiableMap(result);
        });
    }

    private Grant grant(BridgeTransaction view, String key) {
        try {
            refresh(view);
            synchronized (this) {
                var grant = grants.get(key);
                if (grant == null) throw new SecurityException("无权访问此桥");
                return grant;
            }
        } catch (SecurityException denied) {
            view.targetDenied = true;
            throw denied;
        }
    }

    @Override public DataObject scope(String key) {
        var proof = authority();
        return BridgeTransaction.access(proof.identity, view -> {
            var grant = grant(view, key);
            // 范围也可能直接成为业务结果，因此需要在发布和交付时复核。
            DataObject scope = grant.scope;
            boolean watchable = grant.watchable;
            view.verify(() -> proof.verify(key, scope, watchable));
            return scope;
        });
    }

    @Override public DataObject call(String key, DataObject data) {
        return call(key, data, null);
    }

    @Override public DataObject call(String key, DataObject data, DirtyMarkTransfer dirty) {
        return BridgeTransaction.access(authority().identity, view -> call(view, key, data, dirty));
    }

    private DataObject call(BridgeTransaction view, String key, DataObject data, DirtyMarkTransfer dirty) {
        var grant = grant(view, key);
        if (!grant.watchable && (dirty != null || view.readOnly))
            throw new UnsupportedOperationException("该桥不支持监听");
        var input = DataObjectContents.readOnly(data);
        Watch watch = dirty == null ? null : begin(dirty, key, input);
        boolean succeeded = false;
        try {
            DataObject result;
            view.calling = true;
            view.watching = grant.watchable;
            try {
                result = Objects.requireNonNull(grant.method.call(input, watch == null ? null : watch.link.source()));
            } finally {
                view.calling = false;
                view.watching = false;
            }
            // 关闭句柄不会使已经暂存的修改绕过提交复核。
            var proof = authority();
            DataObject scope = grant.scope;
            boolean watchable = grant.watchable;
            proof.verify(key, scope, watchable);
            authority();
            view.verify(() -> proof.verify(key, scope, watchable));
            if (watch != null) view.onFinish(() -> finish(watch, true), () -> finish(watch, false));
            succeeded = true;
            return result;
        } catch (SecurityException denied) {
            view.targetDenied = true;
            throw denied;
        } finally {
            if (!succeeded) {
                // 桥可能已暂存部分结果。上层即使捕获异常也不能再次取得本次事务的提交资格。
                view.rejected = true;
                if (watch != null) finish(watch, false);
            }
        }
    }

    private final class Watch {
        final String key;
        final DataObject input;
        final DirtyMarkTransfer.Link link;
        int pending;
        boolean active;
        volatile boolean removed;

        Watch(DirtyMarkTransfer mark, String key, DataObject input) {
            this.key = key;
            this.input = input;
            link = new DirtyMarkTransfer.Link(mark, () -> !removed && !isClosed());
        }
    }

    private synchronized Watch begin(DirtyMarkTransfer mark, String key, DataObject input) {
        if (closed) throw new IllegalStateException("句柄已关闭");
        var entries = listeners.computeIfAbsent(mark, ignored -> new ArrayList<>());
        for (var entry : entries) {
            if (entry.key.equals(key) && DataObjectContents.same(input, entry.input)) {
                entry.pending++;
                return entry;
            }
        }
        var watch = new Watch(mark, key, input);
        watch.pending++;
        entries.add(watch);
        return watch;
    }

    private void finish(Watch watch, boolean success) {
        synchronized (this) {
            watch.pending--;
            if (closed || watch.removed || watch.active) return;
            if (!success) {
                if (watch.pending == 0) {
                    watch.removed = true;
                    listeners.values().removeIf(group -> group.remove(watch) && group.isEmpty());
                }
                return;
            }
            watch.active = true;
        }
        watch.link.activate();
    }

    @Override public boolean isClosed() {
        var proof = issuer;
        if (!closed && (proof == null || !proof.live())) close();
        return closed;
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        issuer = null;
        listeners.clear();
        grants.clear();
    }
}

package org.blackhuhu.commandsystem.subsystem.database.bridge;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.command.CommandFrame;
import org.blackhuhu.commandsystem.api.backend.command.CommandSource;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.bridge.DataBridge;
import org.blackhuhu.commandsystem.api.database.bridge.DataHandle;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.data_object.DataObjectContents;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;

import java.util.*;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;

/** 签发方法决定每个键的权限。外部只能取得再次经过来源和范围校验的桥。 */
final class BoundHandle implements DataHandle {
    private record Grant(DataObject scope, DataBridge.Watch method, boolean watchable) {}

    static final class Bindings implements Builder {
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
            if (key.isBlank() || grants.putIfAbsent(key,
                    new Grant(DataObjectContents.readOnly(scope), bridge, watchable)) != null)
                throw new IllegalArgumentException("桥键为空或重复 " + key);
            return this;
        }

        @Override public DataHandle build() {
            check();
            if (grants.isEmpty()) throw new SecurityException("没有获准的目标");
            return product = new BoundHandle(issuer, grants);
        }
    }

    private record Issuer(DataObject request, BiFunction<CommandFrame, DataObject, DataHandle> method,
                          BooleanSupplier valid, BooleanSupplier sourceLive, Object owner, RenderContext gui,
                          Side side, CommandSource.Kind kind, UUID id, UUID account) {
        boolean live() {
            return valid.getAsBoolean() && sourceLive.getAsBoolean() && (gui == null || gui.isOpen());
        }

        BoundHandle issue(BridgeFrames.View view) {
            if (!live()) throw new SecurityException("签发来源已失效");
            if (view.issuing || view.calling) throw new IllegalStateException("签发过程发生重入");
            Bindings builder = new Bindings(this);
            view.builder = builder;
            view.issuing = true;
            try {
                var result = method.apply(view.frame, request);
                if (result == null || result != builder.product || !live())
                    throw new SecurityException("签发方法未返回本次授权的句柄");
                return builder.product;
            } finally {
                builder.finished = true;
                view.builder = null;
                view.issuing = false;
            }
        }

        void verify(BridgeFrames.View view, String key, DataObject scope, boolean watchable) {
            var latest = view.within(() -> issue(view)).grants.get(key);
            if (latest == null || watchable != latest.watchable || !contains(latest.scope, scope))
                throw new SecurityException("提交前授权范围发生变化");
        }
    }

    static BoundHandle create(BridgeFrames.View view, DataObject request,
                              BiFunction<CommandFrame, DataObject, DataHandle> method, BooleanSupplier valid) {
        var source = view.frame.source();
        return new Issuer(request, method, valid, view.live, view.owner, view.gui,
                source.side(), source.kind(), source.id(), source.accountId().orElse(null)).issue(view);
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
            var a = outer.values().get(field.getKey());
            var b = field.getValue();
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

    private BridgeFrames.View current() {
        var proof = authority();
        var view = BridgeFrames.active();
        if (view == null || view.issuing || view.calling) throw new IllegalStateException("没有可用的指令帧");
        view.check();
        var source = view.frame.source();
        if (proof.owner != view.owner || proof.gui != view.gui || proof.side != source.side()
                || source.kind() != proof.kind || !Objects.equals(proof.id, source.id())
                || !Objects.equals(proof.account, source.accountId().orElse(null)))
            throw new SecurityException("句柄不属于当前调用者");
        return view;
    }

    private void refresh(BridgeFrames.View view) {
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
        refresh(current());
        var result = new LinkedHashMap<String, DataBridge>();
        synchronized (this) {
            grants.keySet().forEach(key -> result.put(key, data -> call(key, data)));
        }
        return Collections.unmodifiableMap(result);
    }

    private Grant grant(BridgeFrames.View view, String key) {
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
        var view = current();
        var grant = grant(view, key);
        // 后端可能只读取范围就开始计算，甚至直接把范围作为回执。它同样是提交依据。
        var proof = authority();
        DataObject scope = grant.scope;
        boolean watchable = grant.watchable;
        view.verify(active -> proof.verify(active, key, scope, watchable));
        return scope;
    }

    @Override public DataObject call(String key, DataObject data) {
        return call(key, data, null);
    }

    @Override public DataObject call(String key, DataObject data, DirtyMarkTransfer dirty) {
        var view = current();
        var grant = grant(view, key);
        if (!grant.watchable && (dirty != null || view.frame.readOnly()))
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
            proof.verify(view, key, scope, watchable);
            current();
            view.verify(active -> proof.verify(active, key, scope, watchable));
            if (watch != null) view.onFinish(() -> finish(watch, true), () -> finish(watch, false));
            succeeded = true;
            return result;
        } catch (SecurityException denied) {
            view.targetDenied = true;
            throw denied;
        } finally {
            if (!succeeded) {
                // 桥可能已暂存部分结果。上层即使捕获异常也不能再次取得该帧的提交资格。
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

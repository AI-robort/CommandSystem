package org.blackhuhu.commandsystem.database.lua;

import org.blackhuhu.commandsystem.api.database.storage.StartupPlan;
import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.luaRef;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.backend.command.CommandScope;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.blackhuhu.commandsystem.subsystem.lua.LuaCodeLibrary;
import org.blackhuhu.commandsystem.subsystem.lua.LuaCodeLibrary.Program;
import org.blackhuhu.commandsystem.subsystem.lua.LuaEnvironment;
import org.blackhuhu.commandsystem.subsystem.lua.LuaScheduler;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Semaphore;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** 只存在于本账号的 lua_instance 运行态。账号节点来自 load，桥的临时节点仅用于本轮事务。 */
final class LuaAccount {
    private static final System.Logger LOG = System.getLogger(LuaAccount.class.getName());

    private static final class Idle extends WeakReference<LuaInstance> {
        final String id;
        Idle(LuaInstance ref, ReferenceQueue<LuaInstance> queue) {
            super(ref, queue);
            id = ref.id;
        }
    }

    private final DataNode root;
    private final LuaCodeLibrary library;
    final LuaEnvironment environment;
    private final StartupPlan startup;
    private final DataNode plan;
    private final Map<String, LuaInstance> held = new HashMap<>();
    private final Map<String, Idle> idle = new HashMap<>();
    private final ReferenceQueue<LuaInstance> released = new ReferenceQueue<>();
    private final Set<String> saved = new HashSet<>();
    // 异步桥的提交回调可能在另一个线程执行。只串行化账号变更，读文件和编译都在取得许可前完成。
    private final Semaphore gate = new Semaphore(1);
    private volatile boolean stopping;
    private volatile boolean closed;
    boolean recoveryReady;

    LuaAccount(DataNode root, LuaCodeLibrary library) {
        this.root = root;
        this.library = library;
        environment = library.newEnvironment();
        if (!root.hasWorld()) {
            startup = null;
            plan = null;
            return;
        }
        var system = ServerAccountManager.getInstance().getSystemAccount();
        startup = (StartupPlan) system.getDataStorage(StartupPlan.KEY).toCompletableFuture().join();
        plan = system.getDataNode(StartupPlan.KEY).toCompletableFuture().join();
        for (String id : root.childKeys()) {
            var data = root.get(id).orElseThrow();
            var ref = LuaInstance.restore(this, id, data);
            held.put(id, ref);
            saved.add(id);
        }
    }

    CompletionStage<Program> load(AccountTable issuer, String path) {
        return library.load(new LuaCodeLibrary.Source(issuer, path), null);
    }

    LuaScheduler.Lane newLane() { return library.newLane(); }
    PrivateFunctions newFunctions(BooleanSupplier live) { return new PrivateFunctions(live, library.functions()); }
    CommandScope signer(AccountTable issuer) { return library.signer(issuer.commandIdentity()); }

    void start() {
        if (startup == null) return;
        var owner = (AccountTable) ServerAccountManager.getInstance().getDataTable(root.getAccount());
        var pending = locked(() -> {
            recoveryReady = true;
            return held.values().stream().filter(ref -> ref.calls.values().stream().anyMatch(LuaCall::needsRestore)).toList();
        });
        for (var ref : pending) {
            load(owner, ref.path).thenAccept(program -> locked(() -> {
                if (held.get(ref.id) == ref && !ref.destroyed && program.current().getAsBoolean())
                    ref.prepareRestore(program).run();
                return null;
            })).exceptionally(failure -> {
                if (!closed) LOG.log(System.Logger.Level.WARNING, "重建 Lua 代码页失败，保留待恢复记录 " + ref.path, failure);
                return null;
            });
        }
    }

    private void clean() {
        while (released.poll() instanceof Idle old) idle.remove(old.id, old);
    }

    private LuaInstance find(String id) {
        var strong = held.get(id);
        var weak = idle.get(id);
        return strong != null ? strong : weak == null ? null : weak.get();
    }

    void retain(LuaInstance ref) {
        if (ref.creation == luaRef.Creation.MANUAL || !ref.calls.isEmpty()) {
            idle.remove(ref.id);
            held.put(ref.id, ref);
        } else {
            held.remove(ref.id);
            idle.put(ref.id, new Idle(ref, released));
        }
    }

    boolean live() {
        if (stopping || closed) return false;
        try { root.key(); return true; }
        catch (IllegalStateException expired) { return false; }
    }

    <T> T locked(Supplier<T> action) {
        gate.acquireUninterruptibly();
        try {
            if (!live()) throw new IllegalStateException("Lua 账号已关闭");
            clean();
            return action.get();
        } finally {
            gate.release();
        }
    }

    /** 允许已经进入 VM 的片段在停止时提交最后一个安全点。回调由调用者在锁外投递。 */
    Runnable checkpoint(Supplier<Runnable> apply) {
        gate.acquireUninterruptibly();
        try {
            if (closed) return null;
            return apply.get();
        } finally {
            gate.release();
        }
    }

    void finishRefresh(Supplier<Runnable> apply) {
        var notify = checkpoint(() -> stopping ? null : apply.get());
        if (notify != null) notify.run();
    }

    CompletionStage<DataObject> read(AccountTable active, DataNode transaction, LuaStorage.Request request,
                                     DirtyMarkTransfer dirty) {
        if (request.id != null) {
            var existing = select(active, transaction, request, null, dirty);
            if (existing != null) return CompletableFuture.completedStage(existing);
        }
        return library.load(request.source, dirty).thenApply(program ->
                select(active, transaction, request, program, dirty));
    }

    /** 未加载代码时只允许原授权取回待刷新的同一实例，其他申请必须先校验文件网。 */
    private DataObject select(AccountTable active, DataNode transaction, LuaStorage.Request request, Program program,
                              DirtyMarkTransfer dirty) {
        gate.acquireUninterruptibly();
        boolean registered = false;
        try {
            if (stopping || closed || !active.valid() || (program != null && !program.current().getAsBoolean()))
                throw new IllegalStateException("Lua 申请已过期");
            clean();
            // 外层拥有发布时机。上一版继续使用原程序，候选不能提前改变屏幕上的点击行为。
            LuaInstance compatible = null;
            if (request.previous != null) {
                var previous = find(request.previous.getLuaID());
                if (previous != null && previous.owns(request.issuer, request.previous, request.source.path())) {
                    compatible = previous;
                    var view = (LuaInstance.View) request.previous;
                    if (view.program.root() == program.root())
                        return LuaData.object(Map.of("ref", view, "functions", view.functions));
                }
            }
            String id = request.id;
            if (id == null) {
                do { id = UUID.randomUUID().toString(); } while (find(id) != null || saved.contains(id));
            }
            var old = find(id);
            boolean replace = old != null && !old.path.equals(request.source.path());
            if (program == null && (old == null || replace || !old.needsRefresh(request.issuer))) return null;
            var ref = old == null || replace ? new LuaInstance(this, id, request.source.path(), request.creation) : old;
            if (compatible != null) ref.inherit(compatible);
            var restore = program == null ? null : ref.prepareRestore(program);
            var access = active.access();
            var view = ref.view(request.issuer, access);
            var result = LuaData.object(Map.of("ref", view, "functions", view.functions));
            if (replace && saved.contains(id)) transaction.remove(id);
            // 完成授权复核和数据库提交后才能换实例。失败时原 Ref、私有值和帧保持原样。
            active.afterCall(committed -> {
                Runnable notify = null;
                try {
                    if (committed) {
                        if (replace) {
                            notify = old.retire("luaRef已销毁");
                            forgetSaved(old.id);
                        }
                        if (restore != null) {
                            restore.run();
                            view.program = request.pinned ? new Program(() -> true, program.root(), program.functions()) : program;
                        }
                        retain(ref);
                        request.observe(ref, access, dirty);
                    }
                } finally {
                    gate.release();
                }
                if (committed && program == null) dirty.markDirty();
                if (notify != null) notify.run();
            });
            registered = true;
            return result;
        } finally {
            if (!registered) gate.release();
        }
    }

    /** 帧和私有值始终在同一个子节点一次提交。空闲时保留运行态，撤销恢复记录。 */
    void changed(LuaInstance ref) {
        if (startup != null) {
            if (!ref.hasRecoverableCalls()) removeSaved(ref.id);
            else {
                var image = ref.snapshot();
                boolean added = saved.isEmpty() && startup.require(plan, root.getAccount(), LuaStorage.KEY);
                try {
                    root.child(ref.id).put(image);
                    saved.add(ref.id);
                } catch (RuntimeException error) {
                    if (added) startup.remove(plan, root.getAccount(), LuaStorage.KEY);
                    throw error;
                }
            }
        }
        retain(ref);
    }

    void destroy(LuaInstance ref) {
        if (find(ref.id) != ref) throw new IllegalStateException("luaRef已销毁");
        removeSaved(ref.id);
        held.remove(ref.id);
        idle.remove(ref.id);
    }

    private void removeSaved(String id) {
        if (saved.contains(id)) {
            root.remove(id);
            forgetSaved(id);
        }
    }

    private void forgetSaved(String id) {
        if (saved.remove(id) && saved.isEmpty()) startup.remove(plan, root.getAccount(), LuaStorage.KEY);
    }

    /** 停服只等已取得执行权的片段退出。挂起帧和排队帧沿用已提交快照，不把停服当作取消。 */
    CompletionStage<Void> stop() {
        var drains = new ArrayList<CompletableFuture<Void>>();
        var refs = locked(() -> {
            stopping = true;
            var all = new ArrayList<>(held.values());
            for (var entry : idle.values()) {
                var ref = entry.get();
                if (ref != null) all.add(ref);
            }
            // 与停止接收新调用处于同一个短事务，不能让排队帧在两个动作中间启动。
            for (var ref : all) drains.add(ref.stop().toCompletableFuture());
            return all;
        });
        return CompletableFuture.allOf(drains.toArray(CompletableFuture[]::new)).thenRunAsync(() -> {
            var notifications = new ArrayList<Runnable>();
            gate.acquireUninterruptibly();
            try {
                closed = true;
                for (var ref : refs) notifications.add(ref.retire("Lua 账号已停止"));
                held.clear();
                idle.clear();
            } finally {
                gate.release();
            }
            environment.close();
            notifications.forEach(Runnable::run);
        }, Thread::startVirtualThread);
    }
}

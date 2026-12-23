package org.blackhuhu.commandsystem.database.lua;

import org.blackhuhu.commandsystem.api.database.storage.StartupPlan;
import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.luaRef;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.blackhuhu.commandsystem.subsystem.lua.LuaCodeLibrary;
import org.blackhuhu.commandsystem.subsystem.lua.LuaCodeLibrary.Program;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;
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
    private final StartupPlan startup;
    private final DataNode plan;
    private final Map<String, LuaInstance> held = new HashMap<>();
    private final Map<String, Idle> idle = new HashMap<>();
    private final ReferenceQueue<LuaInstance> released = new ReferenceQueue<>();
    private final Set<String> saved = new HashSet<>();
    // 异步桥的提交回调可能在另一个线程执行。只串行化账号变更，读文件和编译都在取得许可前完成。
    private final Semaphore gate = new Semaphore(1);
    private volatile boolean closed;

    LuaAccount(DataNode root) {
        this.root = root;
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

    void start(LuaCodeLibrary library) {
        if (startup == null) return;
        var owner = (AccountTable) ServerAccountManager.getInstance().getDataTable(root.getAccount());
        for (var ref : locked(() -> new ArrayList<>(held.values()))) {
            var source = new LuaCodeLibrary.Source(owner, ref.path);
            library.load(source, null).thenAccept(program -> locked(() -> {
                if (held.get(ref.id) == ref && !ref.destroyed) ref.attach(program);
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

    private void retain(LuaInstance ref) {
        if (ref.creation == luaRef.Creation.MANUAL || !ref.calls.isEmpty()) {
            idle.remove(ref.id);
            held.put(ref.id, ref);
        } else {
            held.remove(ref.id);
            idle.put(ref.id, new Idle(ref, released));
        }
    }

    boolean live() {
        if (closed) return false;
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

    DataObject select(AccountTable active, DataNode transaction, LuaStorage.Request request, Program program,
                      DirtyMarkTransfer dirty) {
        gate.acquireUninterruptibly();
        boolean registered = false;
        try {
            if (closed || !active.valid() || !program.current().getAsBoolean())
                throw new IllegalStateException("Lua 申请已过期");
            clean();
            String id = request.id;
            if (id == null) {
                do { id = UUID.randomUUID().toString(); } while (find(id) != null || saved.contains(id));
            }
            var old = find(id);
            boolean replace = old != null && !old.path.equals(request.source.path());
            var ref = old == null || replace ? new LuaInstance(this, id, request.source.path(), request.creation) : old;
            ref.validate(program);
            var access = active.access();
            var result = LuaData.object(Map.of("ref", ref.view(request.issuer, access)));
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
                        ref.attach(program);
                        retain(ref);
                        request.observe(ref, access, dirty);
                    }
                } finally {
                    gate.release();
                }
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
            if (ref.calls.isEmpty()) removeSaved(ref.id);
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

    /** 每次数据变更已经提交稳定快照。停服只结束本次运行，不把待恢复记录当作取消移除。 */
    void stop() {
        var notifications = locked(() -> {
            closed = true;
            var notify = new ArrayList<Runnable>();
            for (var ref : held.values()) notify.add(ref.retire("Lua 账号已停止"));
            for (var entry : idle.values()) {
                var ref = entry.get();
                if (ref != null) notify.add(ref.retire("Lua 账号已停止"));
            }
            held.clear();
            idle.clear();
            return notify;
        });
        notifications.forEach(Runnable::run);
    }
}

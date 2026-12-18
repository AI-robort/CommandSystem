package org.blackhuhu.commandsystem.backend.command;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry.Code;
import org.blackhuhu.commandsystem.api.backend.command.CommandFrame;
import org.blackhuhu.commandsystem.api.backend.command.CommandSource;
import org.blackhuhu.commandsystem.api.database.bridge.DataHandle;
import org.blackhuhu.commandsystem.api.database.identity.DatabaseIdentity;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.database.bridge.BridgeTransaction;
import org.blackhuhu.commandsystem.database.identity.DatabaseIdentityImpl;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/** 栈只存在于同步执行片段。异步动作在根提交、弹栈后才启动。 */
final class CommandFrameImpl implements CommandFrame {
    private static DataObject snapshot(DataObject data) {
        if (!(data instanceof org.blackhuhu.commandsystem.util.data_object.DataObject))
            throw new IllegalArgumentException("指令帧需要受管的数据对象");
        return data;
    }

    private static final int MAX_DEPTH = 32, MAX_CALLS = 1024;
    static final class Abort extends IllegalStateException {
        final Code code;
        Abort(Code code) { super(code.name()); this.code = code; }
    }

    private final UUID id = UUID.randomUUID();
    private final UUID parentId;
    private final int depth;
    private final Stamp base;
    private final boolean readOnly;
    private final String moduleKey, template;
    private final CommandFrameImpl root;
    private CommandFrameImpl parent;
    private CallOrigin origin;
    private final List<CommandFrameImpl> completed = new ArrayList<>();

    CallOrigin origin() { return origin; }
    private final CommandFrameStoreImpl store;
    private final Map<DataObject, Failure> failures = new IdentityHashMap<>();
    private List<CommandFrameImpl> branches;
    private int remaining = MAX_CALLS;
    private String input;
    private DataObject args;
    private DatabaseIdentityImpl identity;
    private BridgeTransaction view;
    private State state = State.CHECKING;
    private Failure failure;
    private Supplier<? extends CompletionStage<DataObject>> action;
    private CompletableFuture<DataObject> terminal;
    private boolean targetDenied;

    CommandFrameImpl(CallOrigin origin, CommandFrameImpl parent, String input, CommandTarget target, DataObject args) {
        this.origin = origin;
        this.parent = parent;
        this.store = origin.host.frames;
        this.parentId = parent == null ? null : parent.id;
        this.root = parent == null ? this : parent.root;
        this.depth = parent == null ? 0 : parent.depth + 1;
        this.base = parent == null ? store.committedStamp() : parent.base;
        this.readOnly = target.watchable() || parent != null && parent.readOnly;
        this.input = input;
        this.moduleKey = target.moduleKey();
        this.template = target.template();
        this.args = snapshot(args);
    }

    @Override public UUID id() { return id; }
    @Override public UUID rootId() { return root.id; }
    @Override public Optional<UUID> parentId() { return Optional.ofNullable(parentId); }
    @Override public int depth() { return depth; }
    @Override public Stamp baseStamp() { return base; }
    private void requireLiveFrame() {
        if (origin == null) throw new IllegalStateException("帧已结束");
    }

    @Override public String input() { requireLiveFrame(); return input; }
    @Override public String moduleKey() { return moduleKey; }
    @Override public String template() { return template; }
    @Override public DataObject arguments() { requireLiveFrame(); return args; }
    @Override public CommandSource source() { requireLiveFrame(); return origin; }
    @Override public boolean readOnly() { return readOnly; }
    @Override public Optional<MinecraftServer> server() { requireLiveFrame(); return Optional.ofNullable(origin.server); }
    @Override public Optional<ServerPlayer> player() { requireLiveFrame(); return Optional.ofNullable(origin.player.get()); }
    @Override public State state() { return state; }
    @Override public Optional<Failure> failure() { return Optional.ofNullable(failure); }

    DatabaseIdentityImpl boundIdentity() { return identity; }

    @Override public DatabaseIdentity identity() {
        checkActive();
        if (identity == null) throw new SecurityException("本次指令没有数据库身份");
        return identity;
    }

    @Override public DataHandle.Access database() {
        checkActive();
        return view::open;
    }

    private void checkActive() {
        if (state != State.OPEN || view == null || failure != null) throw new IllegalStateException("帧不可用");
        view.check();
    }

    private void fail(Code code, String message) {
        if (failure == null) {
            failure = new Failure(code, message);
            if (view != null) view.reject();
        }
    }

    private Abort abort(Code code) {
        fail(code, CommandResults.message(code));
        return new Abort(failure.code());
    }

    private Abort fatal(Code code) {
        root.abort(code);
        return abort(code);
    }

    @Override public void reject(String message) {
        requireLiveFrame();
        view.check();
        fail(Code.EXECUTION_FAILED, Objects.requireNonNull(message));
        throw new Abort(failure.code());
    }

    @Override public void propagate(DataObject reply) {
        requireLiveFrame();
        view.check();
        var original = failures.get(reply);
        if (original == null) throw new IllegalArgumentException("需要本帧的失败回执");
        fail(original.code(), original.message());
        throw new Abort(failure.code());
    }

    @Override public DataObject call(String input) {
        requireLiveFrame();
        view.check();
        if (depth >= MAX_DEPTH || --root.remaining < 0) throw fatal(Code.EXECUTION_FAILED);
        if (!origin.live()) throw fatal(Code.FORBIDDEN);
        targetDenied = false;
        // 回执可由调用方修改。传播失败时使用交付时的结果，不能伪造失败或篡改错误码。
        var reply = snapshot(origin.host.nested(this, input));
        if (root.failure != null) throw new Abort(root.failure.code());
        Code code = Code.valueOf(reply.get("code", origin.host.objects, String.class));
        if (code != Code.SUCCESS)
            failures.put(reply, new Failure(code, reply.get("message", origin.host.objects, String.class)));
        return reply;
    }

    @Override public List<DataObject> callAll(List<String> inputs, Mode mode) {
        requireLiveFrame();
        view.check();
        if (inputs.isEmpty()) throw new IllegalArgumentException("空指令批次");
        if (inputs.size() > root.remaining) throw fatal(Code.EXECUTION_FAILED);
        boolean parallel = Objects.requireNonNull(mode) == Mode.PARALLEL;
        if (parallel) branches = new ArrayList<>();
        var replies = new ArrayList<DataObject>();
        try {
            for (String child : List.copyOf(inputs)) {
                var reply = call(child);
                replies.add(reply);
                if (failures.containsKey(reply) && !(parallel && targetDenied)) propagate(reply);
            }
            if (parallel) {
                if (branches.isEmpty()) throw abort(Code.FORBIDDEN);
                view.startBranches();
                for (CommandFrameImpl branch : branches) branch.merge();
            }
            return List.copyOf(replies);
        } finally {
            if (parallel) {
                view.endBranches();
                for (var branch : branches) if (branch.state == State.OPEN) {
                    branch.discard();
                    branch.clear();
                }
                branches = null;
            }
        }
    }

    private void merge() {
        try {
            store.merge(parent, this);
            state = State.MERGED;
            root.completed.add(this);
        } catch (ConcurrentModificationException conflict) {
            throw fatal(Code.EXECUTION_FAILED);
        }
    }

    @Override public CompletionStage<DataObject> afterCommit(Supplier<? extends CompletionStage<DataObject>> start) {
        requireLiveFrame();
        view.check();
        if (parent != null || readOnly || terminal != null) throw abort(Code.EXECUTION_FAILED);
        action = Objects.requireNonNull(start);
        terminal = new CompletableFuture<>();
        return terminal;
    }

    void checkReturn(Object result) {
        if ((result instanceof CompletionStage<?> || terminal != null) && result != terminal)
            throw abort(Code.EXECUTION_FAILED);
    }

    private void discard() {
        store.discard(this);
        if (state != State.FAILED) state = State.DISCARDED;
        if (terminal != null) terminal.cancel(false);
        action = null;
    }

    CompletionStage<DataObject> run(CommandTarget target, ModuleHandle<?> owner, CommandSubscription subscription) {
        var results = origin.host.results;
        try {
            if (!origin.live()) throw fatal(Code.FORBIDDEN);
            if (target.caller() != null && target.caller() != origin.side()) throw abort(Code.FORBIDDEN);
            if (parent != null && (!target.synchronousChild() || parent.readOnly && !target.watchable()))
                throw abort(Code.FORBIDDEN);
            state = State.OPEN;
            identity = parent == null ? origin.identity() : parent.identity;
            view = store.open(this);
            var invoked = view.within(() -> target.invoke(this, origin.host, owner, args, origin.account, origin.gui, subscription));
            var future = invoked.toCompletableFuture();
            if (failure != null) throw new Abort(failure.code());
            if (view.rejected()) {
                targetDenied = view.targetDenied() && origin.live();
                throw abort(targetDenied ? Code.FORBIDDEN : Code.EXECUTION_FAILED);
            }
            if (!future.isDone() && action == null && view.hasWork()) throw abort(Code.EXECUTION_FAILED);
            if (future.isDone()) {
                var reply = future.join();
                Code code = Code.valueOf(reply.get("code", origin.host.objects, String.class));
                if (code != Code.SUCCESS) {
                    targetDenied = code == Code.FORBIDDEN && view.targetDenied() && origin.live();
                    fail(code, reply.get("message", origin.host.objects, String.class));
                    discard();
                    return invoked;
                }
                if (parent == null && origin.remote != null) {
                    try { invoked = CompletableFuture.completedFuture(origin.remote.prepare(reply)); }
                    catch (RuntimeException invalid) { throw abort(Code.INTERNAL); }
                }
                if (parent != null) {
                    try { invoked = CompletableFuture.completedFuture(snapshot(reply)); }
                    catch (RuntimeException invalid) { throw abort(Code.EXECUTION_FAILED); }
                }
            }
            if (parent == null) {
                if (origin.remote != null && !origin.remote.canRun()) throw abort(Code.UNAVAILABLE);
                state = State.COMMITTING;
                store.commit(this);
                // 只交接原证和已使用的桥授权，异步回执无需重建调用栈。
                if (origin.remote != null) origin.remote.checks.addAll(view.permissions());
                state = State.COMMITTED;
                if (subscription != null && future.isDone()) subscription.replaceHandles(view.opened());
                if (action != null) startAction();
            } else if (parent.branches != null) {
                parent.branches.add(this);
            } else merge();
            return invoked;
        } catch (SecurityException denied) {
            targetDenied = view != null && view.targetDenied() && origin.live();
            abort(Code.FORBIDDEN);
        } catch (Abort stopped) {
            abort(stopped.code);
        } catch (ConcurrentModificationException conflict) {
            fatal(Code.EXECUTION_FAILED);
        } catch (Exception broken) {
            state = State.FAILED;
            root.state = State.FAILED;
            fatal(Code.INTERNAL);
            origin.host.storageFailure(broken);
        } catch (Error error) {
            discard();
            throw error;
        } finally {
            if (parent != null) parent.targetDenied = targetDenied;
            if (failure != null && state != State.DISCARDED) discard();
            if (this == root) {
                completed.forEach(CommandFrameImpl::clear);
                completed.clear();
            }
            if (state != State.MERGED && state != State.OPEN) clear();
        }
        return CompletableFuture.completedFuture(results.error(failure.code(), failure.message()));
    }

    private void startAction() {
        var start = action;
        var result = terminal;
        action = null;
        try {
            start.get().whenComplete((value, error) -> {
                if (error != null) result.completeExceptionally(error);
                else result.complete(value);
            });
        } catch (RuntimeException fault) {
            result.completeExceptionally(fault);
        }
    }

    private void clear() {
        failures.clear();
        parent = null;
        origin = null;
        identity = null;
        input = null;
        args = null;
        view = null;
    }
}

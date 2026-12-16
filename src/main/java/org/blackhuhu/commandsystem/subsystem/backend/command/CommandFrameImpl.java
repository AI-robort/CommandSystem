package org.blackhuhu.commandsystem.subsystem.backend.command;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry.Code;
import org.blackhuhu.commandsystem.api.backend.command.CommandFrame;
import org.blackhuhu.commandsystem.api.backend.command.CommandSource;
import org.blackhuhu.commandsystem.api.database.command.CommandDataFrame;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.subsystem.database.bridge.BridgeFrames;
import org.blackhuhu.commandsystem.util.data_object.DataObjectContents;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/** 栈只存在于同步执行片段。异步动作在根提交、弹栈后才启动。 */
final class CommandFrameImpl implements CommandFrame {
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
    private final BridgeFrames store;
    private final Set<DataObject> receipts = Collections.newSetFromMap(new IdentityHashMap<>());
    private List<CommandFrameImpl> branches;
    private int remaining = MAX_CALLS;
    private String input;
    private DataObject args;
    private BridgeFrames.View view;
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
        this.args = DataObjectContents.readOnly(args);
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

    @Override public CommandDataFrame database() {
        if (view == null) throw new IllegalStateException("帧已结束");
        if (!view.issuingHere()) view.check();
        return view;
    }

    private void fail(Code code, String message) {
        if (failure == null) failure = new Failure(code, message);
    }

    private Abort abort(Code code) {
        fail(code, origin.host.results.error(code).getString("message"));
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
        if (!receipts.contains(reply) || "SUCCESS".equals(reply.getString("code")))
            throw new IllegalArgumentException("需要本帧的失败回执");
        fail(Code.valueOf(reply.getString("code")), reply.getString("message"));
        throw new Abort(failure.code());
    }

    @Override public DataObject call(String input) {
        requireLiveFrame();
        view.check();
        if (depth >= MAX_DEPTH || --root.remaining < 0) throw fatal(Code.EXECUTION_FAILED);
        if (!origin.live()) throw fatal(Code.FORBIDDEN);
        targetDenied = false;
        // 未命中或参数无效等失败发生在子帧创建前，交给父帧的回执也必须只读。
        var reply = DataObjectContents.readOnly(origin.host.nested(this, input));
        if (root.failure != null) throw new Abort(root.failure.code());
        receipts.add(reply);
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
                if (!"SUCCESS".equals(reply.getString("code")) && !(parallel && targetDenied)) propagate(reply);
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
            view = store.open(this);
            view.bind(origin.database, origin.gui, origin::live, origin.host);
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
                Code code = Code.valueOf(reply.getString("code"));
                if (code != Code.SUCCESS) {
                    targetDenied = code == Code.FORBIDDEN && view.targetDenied() && origin.live();
                    fail(code, reply.getString("message"));
                    discard();
                    return invoked;
                }
                if (parent == null && origin.remote != null) {
                    try { invoked = CompletableFuture.completedFuture(origin.remote.prepare(reply)); }
                    catch (RuntimeException invalid) { throw abort(Code.INTERNAL); }
                }
                if (parent != null) {
                    try { invoked = CompletableFuture.completedFuture(DataObjectContents.readOnly(reply)); }
                    catch (RuntimeException invalid) { throw abort(Code.EXECUTION_FAILED); }
                }
            }
            if (origin.remote != null) retainPermissions(origin, input, target, args, view);
            if (parent == null) {
                if (origin.remote != null && !origin.remote.canRun()) throw abort(Code.UNAVAILABLE);
                state = State.COMMITTING;
                store.commit(this);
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
        var reply = results.error(failure.code());
        if (!failure.message().isEmpty()) reply = reply.with("message", failure.message());
        return CompletableFuture.completedFuture(reply);
    }

    private static void retainPermissions(CallOrigin caller, String input, CommandTarget target,
                                          DataObject args, BridgeFrames.View executed) {
        executed.onPublished(checks -> caller.remote.checks.add(() -> {
            if (!caller.live()) return false;
            // 重新签发时只运行存储授权逻辑，不调用指令或桥，不保留原来的调用栈。
            var probe = new CommandFrameImpl(caller, null, input, target, args);
            probe.state = State.OPEN;
            probe.view = probe.store.open(probe);
            probe.view.bind(caller.database, caller.gui, caller::live, caller.host);
            try {
                checks.forEach(check -> check.accept(probe.view));
                return true;
            } finally {
                probe.discard();
                probe.clear();
            }
        }));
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
        receipts.clear();
        parent = null;
        origin = null;
        input = null;
        args = null;
        view = null;
    }
}

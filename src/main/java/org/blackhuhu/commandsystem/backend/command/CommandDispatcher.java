package org.blackhuhu.commandsystem.backend.command;

import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.backend.command.CommandTree.Route;
import org.blackhuhu.commandsystem.backend.command.CommandTree.Target;
import org.blackhuhu.commandsystem.network.command.CommandSession;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.util.Side;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import static org.blackhuhu.commandsystem.backend.command.CommandResults.error;
import static org.blackhuhu.commandsystem.backend.command.CommandResults.reject;

/** 执行、收包和帧收尾都回到所属端。主线程只运行就绪工作，不等待子调用或网络。 */
public final class CommandDispatcher {
    @FunctionalInterface
    public interface Modules {
        CompletionStage<DataObject> invoke(String key, Function<BackendMethod, CompletionStage<DataObject>> command);
    }

    record Player(UUID playerUuid) implements CallIdentity.PlayerIdentity {}
    private static final System.Logger LOG = System.getLogger(CommandDispatcher.class.getName());
    private static final CallIdentity.SystemIdentity SYSTEM = new CallIdentity.SystemIdentity() {};
    private final Side side;
    private final Executor main;
    private final LongSupplier clock;
    private final CommandTree tree;
    private final Modules modules;
    private final Map<UUID, CommandSession> sessions = new ConcurrentHashMap<>();
    private final Set<RootCall> roots = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;

    public CommandDispatcher(Side side, Executor main, LongSupplier clock, CommandTree tree, Modules modules) {
        this.side = side;
        this.main = main;
        this.clock = clock;
        this.tree = tree;
        this.modules = modules;
    }

    Side side() { return side; }
    void remove(RootCall root) { roots.remove(root); }

    public CommandSession connect(UUID player, BooleanSupplier live, Consumer<Part> output) {
        if (closed) throw new IllegalStateException("后端已关闭");
        if (side == Side.CLIENT) List.copyOf(sessions.values()).forEach(this::disconnect);
        var old = sessions.get(player);
        if (old != null) disconnect(old);
        var session = new CommandSession(player, side, live, output, clock, (exchange, history) -> {
            var root = new RootCall(this, exchange, history);
            roots.add(root);
            return root;
        });
        sessions.put(player, session);
        if (side == Side.SERVER) session.bind();
        return session;
    }

    public void disconnect(CommandSession session) {
        if (session == null || !sessions.remove(session.player(), session)) return;
        session.close();
        for (var root : List.copyOf(roots)) if (root.belongsTo(session)) root.aborted("DISCONNECTED");
    }

    public void tick() {
        for (var session : sessions.values()) {
            if (session.live()) session.tick();
            else disconnect(session);
        }
    }

    public void close() {
        closed = true;
        List.copyOf(sessions.values()).forEach(this::disconnect);
        for (var root : List.copyOf(roots)) root.aborted("UNAVAILABLE");
    }

    public CompletionStage<DataObject> execute(CallIdentity source, String input) {
        if (closed) return reject("UNAVAILABLE");
        if (CommandScope.active() || source == SYSTEM || source instanceof Player) return reject("FORBIDDEN");
        if (source instanceof CallIdentity.PlayerIdentity player && !(source instanceof CallIdentity.SystemIdentity)) {
            var id = player.playerUuid();
            var connection = id == null ? null : sessions.get(id);
            return connection == null ? reject("FORBIDDEN") : start(connection, input, () -> true);
        }
        if (source instanceof CallIdentity.SystemIdentity && !(source instanceof CallIdentity.PlayerIdentity))
            return start(null, input, () -> true);
        return reject("FORBIDDEN");
    }

    /** 仅供本端数据库签发 Lua 视图时固定原连接。账号所有者或离线玩家不能取得系统权限。 */
    public CommandScope luaSigner(CallIdentity source) {
        if (closed) return CommandScope.UNBOUND;
        if (source instanceof CallIdentity.PlayerIdentity player && !(source instanceof CallIdentity.SystemIdentity)) {
            var id = player.playerUuid();
            var connection = id == null ? null : sessions.get(id);
            if (connection != null) return CommandScope.signer(this, connection);
        }
        if (source instanceof CallIdentity.SystemIdentity && !(source instanceof CallIdentity.PlayerIdentity))
            return CommandScope.signer(this, null);
        return CommandScope.UNBOUND;
    }

    CompletionStage<DataObject> start(CommandSession connection, String input, BooleanSupplier permitted) {
        var answer = new CompletableFuture<DataObject>();
        submit(answer, () -> {
            if (!permitted.getAsBoolean()) return reject("REAPPLY");
            if (connection != null && (!connection.live() || sessions.get(connection.player()) != connection))
                return reject("DISCONNECTED");
            CallIdentity identity = connection == null ? SYSTEM : new Player(connection.player());
            var root = new RootCall(this, identity, connection);
            roots.add(root);
            return root.start(input);
        });
        return answer.minimalCompletionStage();
    }

    void submit(CompletableFuture<DataObject> result, Supplier<CompletionStage<DataObject>> start) {
        try {
            main.execute(() -> {
                try {
                    if (closed) {
                        result.complete(error("UNAVAILABLE"));
                        return;
                    }
                    start.get().whenComplete((value, failure) -> {
                        if (failure != null) result.completeExceptionally(failure);
                        else result.complete(value);
                    });
                } catch (RuntimeException failure) {
                    result.completeExceptionally(failure);
                }
            });
        } catch (RuntimeException rejected) {
            result.completeExceptionally(rejected);
        }
    }

    /** 本端发起时传父编号，来自网络时传已核准的本次编号和预期声明。 */
    CompletionStage<DataObject> dispatch(RootCall root, int id, int depth, String input, Route remote) {
        if (closed || !root.active()) return reject("UNAVAILABLE");
        List<String> words;
        try {
            words = new CommandInput(DataObjectTypeRegister.shared()).split(input);
        } catch (IllegalArgumentException invalid) {
            return reject("INVALID_ARGUMENT");
        }
        var target = tree.match(words);
        // 本地、子指令、Lua 及远端执行都按本端声明复核。先拒绝，再绑定参数或构造实例。
        if (target != null && !target.accepts(root.identity())) return reject("FORBIDDEN");
        if (remote != null) {
            if (target == null || target.proxy() || !remote.equals(target.route())) return reject("UNAVAILABLE");
            return invokeLocal(root, id, depth, target, words);
        }
        if (target == null) return reject("UNKNOWN_COMMAND");
        if (target.route().caller() != side) return reject("FORBIDDEN");
        return root.dispatch(id, depth, input, target, words);
    }

    CompletionStage<DataObject> invokeLocal(RootCall root, int id, int depth, Target target, List<String> words) {
        if (!root.active() || closed) return reject("FRAME_CLOSED");
        DataObject args;
        try {
            args = new CommandInput(DataObjectTypeRegister.shared()).bind(target.parameters(), words);
        } catch (IllegalArgumentException invalid) {
            return reject("INVALID_ARGUMENT");
        }
        var frame = new CommandFrameImpl(root, id, depth);
        CompletionStage<DataObject> work;
        var scope = CommandScope.command(this, root.connection(), frame).enter();
        try (scope) {
            work = modules.invoke(target.route().key(), instance -> frame.invoke(target.method().bind(instance), args));
        }
        var answer = new CompletableFuture<DataObject>();
        work.whenComplete((value, failure) -> main.execute(() -> {
            if (failure != null) {
                LOG.log(System.Logger.Level.WARNING, "指令执行失败 " + target.location(), failure);
                answer.completeExceptionally(failure);
            } else answer.complete(value);
        }));
        return answer;
    }

}

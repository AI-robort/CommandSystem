package org.blackhuhu.commandsystem.backend.command;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.backend.command.CommandTree.Route;
import org.blackhuhu.commandsystem.backend.command.CommandTree.Target;
import org.blackhuhu.commandsystem.network.command.CommandExchange;
import org.blackhuhu.commandsystem.network.command.CommandSession;
import org.blackhuhu.commandsystem.util.Side;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;

import static org.blackhuhu.commandsystem.backend.command.CommandResults.error;
import static org.blackhuhu.commandsystem.backend.command.CommandResults.reject;

/** 由本端主线程串行管理。客户端首次跨端时冻结本地记录，后续新申请一律由服务端批准。 */
final class RootCall implements CommandExchange.Receiver {
    static final int MAX_DEPTH = 32;
    static final int MAX_CALLS = 1024;
    private final CommandDispatcher host;
    private final CallIdentity identity;
    private final CommandSession session;
    private final Map<Integer, Node> frames = new HashMap<>();
    private final CompletableFuture<DataObject> result = new CompletableFuture<>();
    private CommandExchange exchange;
    private int issued;
    private volatile boolean active = true;

    private static final class Node {
        final int parent;
        final int depth;
        final Side executor;
        boolean done;

        Node(int parent, int depth, Side executor) {
            this.parent = parent;
            this.depth = depth;
            this.executor = executor;
        }
    }

    RootCall(CommandDispatcher host, CallIdentity identity, CommandSession session) {
        this.host = host;
        this.identity = identity;
        this.session = session;
    }

    RootCall(CommandDispatcher host, CommandExchange exchange, byte[] history) {
        this(host, new CommandDispatcher.Player(exchange.session().player()), exchange.session());
        this.exchange = exchange;
        if (history.length > 0) restore(history);
    }

    CallIdentity identity() { return identity; }
    CommandSession connection() { return session; }
    boolean active() { return active; }
    boolean belongsTo(CommandSession connection) { return session == connection; }

    CompletionStage<DataObject> start(String input) {
        host.dispatch(this, 0, 0, input, null).whenComplete((data, failure) -> {
            if (!active) return;
            active = false;
            host.remove(this);
            if (exchange != null) exchange.finish();
            if (failure != null) result.completeExceptionally(failure);
            else result.complete(data);
        });
        return result;
    }

    void child(int parent, int depth, String input, CompletableFuture<DataObject> child, BooleanSupplier permitted) {
        host.submit(child, () -> {
            if (!active) return reject("FRAME_CLOSED");
            if (!permitted.getAsBoolean()) return reject("REAPPLY");
            if (session != null && !session.live()) return reject("DISCONNECTED");
            if (depth >= MAX_DEPTH) return reject("DEPTH_LIMIT");
            return host.dispatch(this, parent, depth + 1, input, null);
        });
    }

    /** 已在当前端完成路径匹配。对端请求走 receive，绝不再按根指令登记。 */
    CompletionStage<DataObject> dispatch(int parent, int depth, String input, Target target, List<String> words) {
        if (target.proxy() && session == null) return reject("FORBIDDEN");
        boolean client = host.side() == Side.CLIENT;
        int id = 0;
        if (depth == 0) {
            frames.put(0, new Node(0, 0, target.route().executor()));
        } else {
            if (issued >= MAX_CALLS) return reject("CALL_LIMIT");
            id = ++issued * (client ? 1 : -1);
            if (!client || exchange == null && !target.proxy()) {
                String denied = admit(id, parent, depth, host.side(), target.route().executor());
                if (denied != null) return reject(denied);
            }
        }

        int call = id;
        CompletionStage<DataObject> work;
        if (target.proxy()) {
            if (exchange == null) {
                byte[] history = client && depth > 0 ? snapshot() : new byte[0];
                exchange = session.open(this, history);
                if (exchange == null) {
                    aborted("UNAVAILABLE");
                    return reject("UNAVAILABLE");
                }
            }
            work = exchange.request(id, parent, depth, target.route(), input);
        } else if (client && exchange != null) {
            // 接管后即使是客户端本地子调用，也不能继续使用交接前的余额。
            work = exchange.request(id, parent, depth, null, null).thenCompose(permit -> {
                if (permit.get("errorCode").isPresent()) return CompletableFuture.completedFuture(permit);
                if (!active) return reject("FRAME_CLOSED");
                return host.invokeLocal(this, call, depth, target, words);
            });
        } else {
            work = host.invokeLocal(this, id, depth, target, words);
        }
        return work.whenComplete((value, failure) -> {
            markDone(call);
            if (client && active && call != 0 && !target.proxy() && exchange != null) exchange.finished(call);
        });
    }

    @Override public CompletionStage<DataObject> receive(int id, int parent, int depth, Route route, String input) {
        if (!active) return reject("FRAME_CLOSED");
        if (id == 0) {
            if (!frames.isEmpty() || depth != 0 || parent != 0 || route == null) return reject("FORBIDDEN");
            frames.put(0, new Node(0, 0, host.side()));
        } else if (host.side() == Side.SERVER) {
            String denied = admit(id, parent, depth, Side.CLIENT, route == null ? Side.CLIENT : Side.SERVER);
            if (denied != null) return reject(denied);
            if (route == null) return CompletableFuture.completedFuture(new org.blackhuhu.commandsystem.util.data_object.DataObject());
        } else if (depth < 1 || depth > MAX_DEPTH || route == null) {
            return reject("FORBIDDEN");
        }
        return host.dispatch(this, id, depth, input, route).whenComplete((value, failure) -> markDone(id));
    }

    private String admit(int id, int parent, int depth, Side caller, Side executor) {
        var previous = frames.get(parent);
        if (previous == null || previous.done || previous.executor != caller
                || depth != previous.depth + 1 || frames.containsKey(id)) return "FORBIDDEN";
        if (depth > MAX_DEPTH) return "DEPTH_LIMIT";
        if (frames.size() - 1 >= MAX_CALLS) return "CALL_LIMIT";
        frames.put(id, new Node(parent, depth, executor));
        return null;
    }

    private void markDone(int id) {
        var node = frames.get(id);
        if (node != null) node.done = true;
    }

    @Override public void finished(int id) {
        var node = frames.get(id);
        if (node != null && node.executor == Side.CLIENT) node.done = true;
    }

    // 首次移交时，已有帧均在客户端按 0..n 创建。每个 short 保存父编号，按位取反表示已结束。
    private byte[] snapshot() {
        var buffer = ByteBuffer.allocate(frames.size() * Short.BYTES);
        for (int i = 0; i < frames.size(); i++) {
            var node = frames.get(i);
            buffer.putShort((short) (node.done ? ~node.parent : node.parent));
        }
        return buffer.array();
    }

    private void restore(byte[] history) {
        if (host.side() != Side.SERVER || history.length % 2 != 0 || history.length > (MAX_CALLS + 1) * 2)
            throw new IllegalArgumentException("无效的调用记录");
        var buffer = ByteBuffer.wrap(history);
        while (buffer.hasRemaining()) {
            int id = frames.size();
            int value = buffer.getShort();
            int parent = value < 0 ? ~value : value;
            if (id == 0 ? value != 0 : parent >= id || frames.get(parent).done && value >= 0)
                throw new IllegalArgumentException("无效父帧");
            var node = new Node(parent, id == 0 ? 0 : frames.get(parent).depth + 1, Side.CLIENT);
            if (node.depth > MAX_DEPTH) throw new IllegalArgumentException("子帧超深");
            node.done = value < 0;
            frames.put(id, node);
        }
    }

    @Override public void aborted(String reason) {
        if (!active) return;
        active = false;
        host.remove(this);
        result.complete(error(reason));
    }
}

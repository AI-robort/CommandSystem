package org.blackhuhu.commandsystem.network.command;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.backend.command.CommandTree.Route;
import org.blackhuhu.commandsystem.util.Side;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import static org.blackhuhu.commandsystem.backend.command.CommandResults.error;
import static org.blackhuhu.commandsystem.backend.command.CommandResults.reject;
import static org.blackhuhu.commandsystem.network.command.CommandWire.*;

/** 同一根指令的双向请求。接管确认独立于执行回执，双方可在父调用等待时继续发起子指令。 */
public final class CommandExchange {
    public interface Receiver {
        CompletionStage<DataObject> receive(int id, int parent, int depth, Route route, String input);
        void finished(int id);
        void aborted(String reason);
    }

    private final CommandSession session;
    private final long root;
    private final long started;
    private final Map<Integer, CompletableFuture<DataObject>> pending = new HashMap<>();
    private final Set<Integer> received = new HashSet<>();
    private final Set<Integer> earlyReplies = new HashSet<>();
    private final ArrayDeque<Runnable> deferred = new ArrayDeque<>();
    private Receiver receiver;
    private byte[] firstHistory;
    private int openingId;
    private boolean waiting;
    private boolean ended;

    CommandExchange(CommandSession session, long root, byte[] history, long started) {
        this.session = session;
        this.root = root;
        this.firstHistory = history;
        this.started = started;
    }

    public CommandSession session() { return session; }
    void attach(Receiver receiver) { this.receiver = receiver; }
    boolean expired(long now, long timeout) { return now - started >= timeout; }

    /** route 为空表示客户端本地子调用只需申请次数，不发送业务参数。 */
    public CompletionStage<DataObject> request(int id, int parent, int depth, Route route, String input) {
        if (ended || !session.live()) return reject("DISCONNECTED");
        var message = session.message(route == null ? "permit" : "call", root, id);
        message.put("parent", (long) parent);
        message.put("depth", (long) depth);
        if (route != null) message.put(Map.of("key", route.key(), "version", route.version(),
                "template", route.template(), "input", input));
        var result = new CompletableFuture<DataObject>();
        if (pending.putIfAbsent(id, result) != null) throw new IllegalStateException("重复申请 " + id);
        if (firstHistory != null) {
            message.put("history", firstHistory);
            firstHistory = null;
            openingId = id;
            waiting = true;
            transmit(message);
        } else afterAck(() -> transmit(message));
        return result;
    }

    public void finished(int id) {
        if (!ended) afterAck(() -> transmit(session.message("done", root, id)));
    }

    private void afterAck(Runnable action) {
        if (waiting) deferred.addLast(action);
        else if (!ended) action.run();
    }

    private void transmit(DataObject message) {
        try {
            session.send(message);
        } catch (RuntimeException failure) {
            abort(session.live() ? "NOT_TRANSFERABLE" : "DISCONNECTED");
        }
    }

    void receive(String kind, int id, DataObject message) {
        if (ended) return;
        switch (kind) {
            case "ack" -> {
                if (!waiting || id != openingId) return;
                waiting = false;
                while (!deferred.isEmpty() && !ended) deferred.removeFirst().run();
            }
            case "busy" -> abort("UNAVAILABLE");
            case "close" -> abort("FRAME_CLOSED");
            case "reply", "exception" -> {
                if (!pending.containsKey(id)) return;
                var value = kind.equals("reply") ? field(message, "data", DataObject.class) : null;
                if (waiting && !earlyReplies.add(id)) return;
                afterAck(() -> {
                    earlyReplies.remove(id);
                    var result = pending.remove(id);
                    if (result == null) return;
                    if (value != null) result.complete(value);
                    else result.completeExceptionally(new IllegalStateException("对端指令执行失败"));
                });
            }
            case "done" -> {
                if (session.side() == Side.SERVER && id > 0) receiver.finished(id);
            }
            case "call", "permit" -> {
                if (id != 0 && (id > 0) != (session.side() == Side.SERVER)) return;
                if (kind.equals("permit") && (id == 0 || session.side() != Side.SERVER)) return;
                if (message.get("history").isPresent()) transmit(session.message("ack", root, id));
                if (ended) return;
                if (received.contains(id)) {
                    session.replay(root, id, message);
                    return;
                }
                var peer = session.side() == Side.SERVER ? Side.CLIENT : Side.SERVER;
                boolean execute = kind.equals("call");
                int parent = number(message, "parent");
                int depth = number(message, "depth");
                Route route = execute ? new Route(field(message, "key", String.class),
                        field(message, "version", String.class), field(message, "template", String.class),
                        peer, session.side()) : null;
                String input = execute ? field(message, "input", String.class) : null;
                received.add(id);
                afterAck(() -> receiver.receive(id, parent, depth, route, input)
                        .whenComplete((data, failure) -> reply(id, message, data, failure)));
            }
        }
    }

    private void reply(int id, DataObject request, DataObject data, Throwable failure) {
        if (ended) return;
        if (failure != null || data == null) {
            transmit(session.message("exception", root, id));
            return;
        }
        try {
            if (transferable(data)) {
                var message = session.message("reply", root, id);
                message.put("data", data);
                session.respond(root, id, request, message);
                return;
            }
        } catch (RuntimeException malformed) {
            // 包括完整成品加上消息头后超过传输上限的情况。
        }
        var fallback = session.message("reply", root, id);
        fallback.put("data", error("NOT_TRANSFERABLE"));
        transmit(fallback);
    }

    public void finish() {
        if (ended) return;
        transmit(session.message("close", root, 0));
        abort("FRAME_CLOSED");
    }

    void abort(String reason) {
        if (ended) return;
        ended = true;
        session.forget(root);
        deferred.clear();
        earlyReplies.clear();
        receiver.aborted(reason);
        pending.values().forEach(f -> f.complete(error(reason)));
        pending.clear();
    }
}

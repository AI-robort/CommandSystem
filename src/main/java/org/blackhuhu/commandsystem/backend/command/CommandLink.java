package org.blackhuhu.commandsystem.backend.command;

import net.minecraft.server.level.ServerPlayer;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry.Code;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandChannel;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandMessage.*;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandMessage;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandRoute;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.network.command.CommandWire;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/** 每条连接有各自的入口清单、请求历史和两个方向的订阅。所有表仅在所属游戏线程修改。 */
final class CommandLink implements CommandChannel {
    private static final int MAX_PENDING = 64, MAX_WATCHES = 256, PER_TICK = 32;
    private static final int HISTORY = 256, HISTORY_BYTES = 4 * 1024 * 1024;
    private static final long TIMEOUT = TimeUnit.SECONDS.toNanos(30);
    private final CommandRuntime host;
    private final Open binding;
    private final Peer peer;
    private final UUID playerId;
    private final CommandWire wire;
    private volatile State state = State.NEGOTIATING;
    private volatile Map<UUID, CommandRoute> routes = Map.of();
    private Map<UUID, CommandRoute> exposed = Map.of(), advertised = Map.of();
    private Map<CommandRoute, UUID> routeIds = Map.of();
    private long localVersion = -1, remoteVersion, catalogRevision, sequence;
    private final Map<Long, Waiting> waiting = new HashMap<>();
    private final Map<Long, Outgoing> outgoing = new HashMap<>();
    private final Map<Long, RemoteCall> running = new HashMap<>();
    private final Map<Long, Incoming> incoming = new HashMap<>();
    private final LinkedHashMap<Long, RemoteCall> history = new LinkedHashMap<>();
    private final NavigableSet<Long> cancelled = new TreeSet<>();
    private long retired;
    private int historyBytes, admitted, negotiatingTicks;
    private static final boolean DIAGNOSTICS = Boolean.getBoolean("commandsystem.commandCheck");

    CommandLink(CommandRuntime host, Open binding, Peer peer, UUID playerId) {
        this.host = host;
        this.binding = binding;
        this.peer = peer;
        this.playerId = playerId;
        wire = new CommandWire(host.objects);
    }

    @Override public Open binding() { return binding; }
    @Override public Side localSide() { return host.side; }
    @Override public State state() { return state; }
    @Override public Map<UUID, CommandRoute> routes() { return routes; }
    UUID playerId() { return playerId; }
    ServerPlayer player() { return peer.player().orElse(null); }
    boolean samePeer(Peer candidate) { return peer == candidate; }
    boolean live() { return state != State.CLOSED && peer.active(); }
    DataObject forwarded(DataObject reply) { return host.results.forwarded(reply); }
    int encodedLength(CommandMessage message) { return host.objects.objectCodec().encode(wire.encode(message), host.objects).length; }

    void start() {
        if (DIAGNOSTICS) com.mojang.logging.LogUtils.getLogger().info("COMMAND_OPEN {} {} {}", host.side, playerId, binding);
        if (localSide() == Side.SERVER) peer.send(binding);
        publish();
    }

    private void publish() {
        localVersion = host.routesVersion();
        var next = host.exports();
        if (catalogRevision == 0 || !exposed.equals(next)) {
            exposed = next;
            transmit(new Catalog(binding.sessionId(), ++catalogRevision, exposed));
        }
        negotiate();
    }

    private void negotiate() {
        if (remoteVersion == 0 || !live()) return;
        var agreed = new HashMap<UUID, CommandRoute>();
        var index = new HashMap<CommandRoute, UUID>();
        advertised.forEach((id, route) -> {
            if (host.accepts(route)) {
                agreed.put(id, route);
                index.put(route, id);
            }
        });
        routes = Map.copyOf(agreed);
        routeIds = Map.copyOf(index);
        state = State.READY;
        if (DIAGNOSTICS) com.mojang.logging.LogUtils.getLogger().info("COMMAND_READY {} {} {} exports={} routes={}",
                host.side, playerId, binding.generation(), exposed.size(), routes.size());
        for (var sub : List.copyOf(outgoing.values()))
            if (!agreed.containsKey(sub.route)) stop(sub, Code.COMMAND_DISABLED, true);
        for (var call : List.copyOf(waiting.values()))
            if (!agreed.containsKey(call.request.routeId())) finishWaiting(call, Code.COMMAND_DISABLED);
    }

    boolean publicEntry(UUID id) {
        return exposed.containsKey(id) && (localVersion == host.routesVersion() || host.exports().containsKey(id));
    }

    RemoteCall accepted(Request request) {
        RemoteCall call = running.get(request.requestId());
        return live() && call != null && call.request == request ? call : null;
    }

    private void transmit(CommandMessage message) {
        if (!live()) { close(); return; }
        try { peer.send(message); }
        catch (RuntimeException failed) { close(); }
    }

    private static final class Outgoing {
        final long id;
        final UUID route;
        final String input;
        final WeakReference<DirtyMarkTransfer> mark;
        final WeakReference<CommandSubscription> watch;
        long inFlight, latest, delivered;
        boolean active;

        Outgoing(long id, UUID route, String input, DirtyMarkTransfer mark, CommandSubscription watch) {
            this.id = id;
            this.route = route;
            this.input = input;
            this.mark = new WeakReference<>(mark);
            this.watch = new WeakReference<>(watch);
        }

        void notifyChange() {
            var target = mark.get();
            if (active && inFlight == 0 && target != null && latest > delivered) {
                delivered = latest;
                target.markDirty();
            }
        }
    }

    private record Waiting(Request request, Outgoing sub, CallOrigin origin, long started,
                           CompletableFuture<DataObject> result) {}

    CompletionStage<DataObject> forward(CommandRoute route, String input, CommandSubscription watch, CallOrigin origin) {
        var id = routeIds.get(route);
        if (id == null) return host.results.reject(Code.UNAVAILABLE);
        if (watch != null && !watch.attach(this)) return host.results.reject(Code.COMMAND_DISABLED);
        return submit(id, input, watch == null ? null : watch.link.source(), watch, origin);
    }

    @Override public CompletionStage<DataObject> send(UUID routeId, String input, DirtyMarkTransfer dirty) {
        var result = new CompletableFuture<DataObject>();
        host.onMain(() -> {
            try {
                submit(routeId, input, dirty, null, null).whenComplete((value, failure) ->
                        result.complete(failure == null ? value : host.results.error(Code.INTERNAL)));
            } catch (RuntimeException invalid) {
                result.complete(host.results.error(Code.INVALID_ARGUMENT));
            }
        });
        return result.minimalCompletionStage();
    }

    private CompletionStage<DataObject> submit(UUID routeId, String input, DirtyMarkTransfer dirty,
                                               CommandSubscription watch, CallOrigin origin) {
        if (!live() || state != State.READY || waiting.size() >= MAX_PENDING || sequence == Long.MAX_VALUE)
            return host.results.reject(Code.UNAVAILABLE);
        var route = routes.get(routeId);
        if (route == null || localVersion != host.routesVersion() && !host.accepts(route))
            return host.results.reject(Code.COMMAND_DISABLED);
        if (input.getBytes(StandardCharsets.UTF_8).length > CommandWire.MAX_INPUT
                || origin == null && !host.matches(route, input))
            return host.results.reject(Code.INVALID_ARGUMENT);
        long id = ++sequence;
        Outgoing sub = null;
        if (dirty != null && route.watchable()) {
            for (var item : outgoing.values()) if (item.mark.get() == dirty) { sub = item; break; }
            if (sub != null) {
                if (!sub.route.equals(routeId) || !sub.input.equals(input)) return host.results.reject(Code.FORBIDDEN);
                if (sub.inFlight != 0) return waiting.get(sub.inFlight).result.minimalCompletionStage();
            } else {
                if (outgoing.size() >= MAX_WATCHES) return host.results.reject(Code.UNAVAILABLE);
                sub = new Outgoing(id, routeId, input, dirty, watch);
                outgoing.put(id, sub);
            }
            sub.inFlight = id;
        }
        var msg = new Request(binding.sessionId(), id, routeId, input, sub == null ? 0 : sub.id);
        var pending = new Waiting(msg, sub, origin, System.nanoTime(), new CompletableFuture<>());
        waiting.put(id, pending);
        transmit(msg);
        return pending.result.minimalCompletionStage();
    }

    private void reply(Reply message) {
        var pending = waiting.get(message.requestId());
        if (pending == null || pending.request.subscriptionId() != message.subscriptionId()) return;
        if (pending.origin != null && !pending.origin.live()) { finishWaiting(pending, Code.UNAVAILABLE); return; }
        DataObject result = forwarded(message.result());
        waiting.remove(message.requestId());
        var sub = pending.sub;
        if (sub != null) {
            sub.inFlight = 0;
            if (result.get("code").orElseThrow().toJava(String.class).equals(Code.SUCCESS.name())) {
                sub.active = true;
                sub.delivered = Math.max(sub.delivered, message.revision());
            } else if (!sub.active) outgoing.remove(sub.id);
        }
        pending.result.complete(result);
        if (sub != null && outgoing.containsKey(sub.id)) sub.notifyChange();
    }

    private void finishWaiting(Waiting pending, Code reason) {
        if (waiting.remove(pending.request.requestId()) == null) return;
        if (pending.sub != null) {
            pending.sub.inFlight = 0;
            stop(pending.sub, reason, true);
        }
        pending.result.complete(host.results.error(reason));
    }

    private void stop(Outgoing sub, Code reason, boolean cancel) {
        if (outgoing.remove(sub.id) == null) return;
        if (sub.inFlight != 0) {
            var pending = waiting.remove(sub.inFlight);
            if (pending != null) pending.result.complete(host.results.error(reason));
        }
        var watch = sub.watch.get();
        if (watch != null) watch.close();
        if (cancel && live()) transmit(new Cancel(binding.sessionId(), sub.id));
    }

    @Override public void unwatch(DirtyMarkTransfer dirty) {
        if (dirty == null) return;
        host.onMain(() -> {
            for (var item : List.copyOf(outgoing.values()))
                if (item.mark.get() == dirty) stop(item, Code.UNAVAILABLE, true);
        });
    }

    @Override public void receive(CommandMessage message) {
        if (!live() || !binding.sessionId().equals(message.sessionId())) return;
        switch (message) {
            case Open ignored -> throw new IllegalArgumentException("通道不接受会话切换");
            case Catalog catalog -> {
                if (catalog.revision() <= remoteVersion) return;
                if (catalog.routes().size() > CommandWire.MAX_ROUTES ||
                        new HashSet<>(catalog.routes().values()).size() != catalog.routes().size())
                    throw new IllegalArgumentException("无效指令清单");
                for (var entry : catalog.routes().entrySet()) {
                    var previous = advertised.get(entry.getKey());
                    if (previous != null && !previous.equals(entry.getValue()))
                        throw new IllegalArgumentException("指令入口标识被复用");
                }
                remoteVersion = catalog.revision();
                advertised = Map.copyOf(catalog.routes());
                negotiate();
            }
            case Request request -> request(request);
            case Reply reply -> reply(reply);
            case Dirty dirty -> {
                var sub = outgoing.get(dirty.subscriptionId());
                if (sub != null && dirty.revision() > sub.latest) {
                    sub.latest = dirty.revision();
                    sub.notifyChange();
                }
            }
            case Cancel cancel -> {
                long id = cancel.subscriptionId();
                retireSubscription(id);
                release(id);
            }
            case Revoked revoked -> {
                var sub = outgoing.get(revoked.subscriptionId());
                if (sub != null) stop(sub, revoked.reason(), false);
            }
        }
    }

    private static final class Incoming {
        final Request first;
        final DirtyMarkTransfer mark = new DirtyMarkTransfer();
        long revision, inFlight;
        RemoteCall last;
        Incoming(Request first) { this.first = first; }
    }

    private void request(Request msg) {
        long id = msg.requestId(), subId = msg.subscriptionId();
        var old = running.get(id);
        if (old == null) old = history.get(id);
        if (old != null) {
            if (!msg.equals(old.request)) throw new IllegalArgumentException("指令请求编号冲突");
            if (old.reply != null) {
                if (++admitted > PER_TICK) { reject(msg, Code.UNAVAILABLE); return; }
                if (!publicEntry(msg.routeId()) || subId != 0 && !incoming.containsKey(subId))
                    reject(msg, Code.COMMAND_DISABLED);
                else if (old.visible()) transmit(old.reply);
                else {
                    forget(old);
                    reject(msg, Code.FORBIDDEN);
                }
            }
            return;
        }
        if (id <= retired || ++admitted > PER_TICK || running.size() >= MAX_PENDING) {
            retired = Math.max(retired, id);
            reject(msg, Code.UNAVAILABLE);
            return;
        }
        var route = exposed.get(msg.routeId());
        if (route == null || !publicEntry(msg.routeId())) { refuse(msg, Code.COMMAND_DISABLED); return; }
        Incoming sub = null;
        if (subId != 0) {
            if (!route.watchable() || cancelled.contains(subId)) { refuse(msg, Code.FORBIDDEN); return; }
            sub = incoming.get(subId);
            if (sub == null) {
                if (subId != id || incoming.size() >= MAX_WATCHES) { refuse(msg, Code.UNAVAILABLE); return; }
                sub = new Incoming(msg);
                incoming.put(subId, sub);
            } else if (sub.inFlight != 0 || !sub.first.routeId().equals(msg.routeId())
                    || !sub.first.input().equals(msg.input())) {
                refuse(msg, Code.FORBIDDEN);
                return;
            }
            sub.inFlight = id;
            if (sub.mark.markClean()) sub.revision++;
        }
        var call = new RemoteCall(this, msg, sub == null ? 0 : sub.revision);
        running.put(id, call);
        try {
            host.inbound(this, call, sub == null ? null : sub.mark).whenComplete((value, failure) ->
                    host.onMain(() -> complete(call, failure == null ? value : host.results.error(Code.INTERNAL))));
        } catch (RuntimeException error) {
            complete(call, host.results.error(Code.INTERNAL));
        }
    }

    private void reject(Request request, Code reason) {
        transmit(new Reply(binding.sessionId(), request.requestId(), request.subscriptionId(), 0, host.results.error(reason)));
    }

    private void refuse(Request msg, Code reason) {
        var call = new RemoteCall(this, msg, 0);
        running.put(msg.requestId(), call);
        complete(call, host.results.error(reason));
    }

    private void complete(RemoteCall call, DataObject result) {
        var msg = call.request;
        if (!running.remove(msg.requestId(), call) || !live()) return;
        Incoming sub = incoming.get(msg.subscriptionId());
        if (sub != null && sub.inFlight != msg.requestId()) sub = null;
        if (!publicEntry(msg.routeId())) result = host.results.error(Code.COMMAND_DISABLED);
        else if (!call.visible()) result = host.results.error(Code.FORBIDDEN);
        try {
            result = call.prepare(result);
        } catch (RuntimeException invalid) {
            result = call.prepare(host.results.error(Code.INTERNAL));
        }
        Code code = Code.valueOf(result.get("code").orElseThrow().toJava(String.class));
        var response = new Reply(binding.sessionId(), msg.requestId(), msg.subscriptionId(),
                code == Code.SUCCESS ? call.revision : 0, result);
        // 大于整个历史窗口的回执仍须发送一次，淘汰只影响后续重发。
        call.reply = response;
        remember(call);
        if (sub != null) {
            sub.inFlight = 0;
            if (code == Code.SUCCESS) sub.last = call;
            else if (sub.last == null) release(sub.first.subscriptionId());
        }
        transmit(response);
        if (sub != null && (code == Code.FORBIDDEN || code == Code.COMMAND_DISABLED) && sub.last != null)
            revoke(sub, code);
    }

    private void remember(RemoteCall call) {
        history.put(call.request.requestId(), call);
        historyBytes += call.bytes;
        while (history.size() > HISTORY || historyBytes > HISTORY_BYTES) {
            forget(history.firstEntry().getValue());
        }
        cancelled.headSet(retired, true).clear();
    }

    private void forget(RemoteCall call) {
        long id = call.request.requestId();
        if (history.remove(id) == null) return;
        historyBytes -= call.bytes;
        retired = Math.max(retired, id);
        call.dropResult();
    }

    private void retireSubscription(long id) {
        if (id <= retired) return;
        cancelled.add(id);
        if (cancelled.size() > HISTORY) retired = Math.max(retired, cancelled.pollFirst());
    }

    private void release(long id) {
        var sub = incoming.remove(id);
        if (sub == null) return;
        if (sub.inFlight != 0) {
            running.remove(sub.inFlight);
            retired = Math.max(retired, sub.inFlight);
        }
        for (var item : List.copyOf(history.values()))
            if (item.request.subscriptionId() == id) forget(item);
        host.unwatch(sub.mark);
    }

    private void revoke(Incoming sub, Code reason) {
        long id = sub.first.subscriptionId();
        retireSubscription(id);
        release(id);
        transmit(new Revoked(binding.sessionId(), id, reason));
    }

    @Override public void tick() { tick(System.nanoTime()); }

    void tick(long now) {
        if (!live()) { close(); return; }
        if (localVersion != host.routesVersion()) publish();
        if (state == State.NEGOTIATING && ++negotiatingTicks % 40 == 0) {
            if (localSide() == Side.SERVER) transmit(binding);
            transmit(new Catalog(binding.sessionId(), catalogRevision, exposed));
        }
        admitted = 0;
        for (var item : List.copyOf(waiting.values())) {
            if (now - item.started >= TIMEOUT || item.origin != null && !item.origin.live())
                finishWaiting(item, Code.UNAVAILABLE);
        }
        for (var item : List.copyOf(outgoing.values())) {
            var watch = item.watch.get();
            if (item.mark.get() == null || watch != null && !watch.link.live())
                stop(item, Code.UNAVAILABLE, true);
        }
        for (var call : List.copyOf(running.values())) {
            if (now - call.started >= TIMEOUT) complete(call, host.results.error(Code.UNAVAILABLE));
        }
        for (var sub : List.copyOf(incoming.values())) {
            if (!publicEntry(sub.first.routeId())) { revoke(sub, Code.COMMAND_DISABLED); continue; }
            if (sub.last == null) continue;
            if (!host.watching(sub.mark)) { revoke(sub, Code.UNAVAILABLE); continue; }
            if (!sub.mark.markClean()) continue;
            if (!sub.last.visible()) { revoke(sub, Code.FORBIDDEN); continue; }
            transmit(new Dirty(binding.sessionId(), sub.first.subscriptionId(), ++sub.revision));
        }
    }

    @Override public void close() {
        if (state == State.CLOSED) return;
        state = State.CLOSED;
        if (DIAGNOSTICS) com.mojang.logging.LogUtils.getLogger().info("COMMAND_CLOSE {} {} {}", host.side, playerId, binding.generation());
        host.disconnected(this);
        routes = exposed = advertised = Map.of();
        routeIds = Map.of();
        for (var sub : List.copyOf(outgoing.values())) stop(sub, Code.UNAVAILABLE, false);
        for (var pending : List.copyOf(waiting.values())) finishWaiting(pending, Code.UNAVAILABLE);
        for (var id : List.copyOf(incoming.keySet())) release(id);
        running.clear();
        history.clear();
        cancelled.clear();
    }
}

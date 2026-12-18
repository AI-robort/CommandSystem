package org.blackhuhu.commandsystem.database.client;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.ValueContainer;
import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.data_base_client.ClientDatabaseRegistry;
import org.blackhuhu.commandsystem.database.DatabaseProtocol.Tag;
import org.blackhuhu.commandsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.database.DirtyListeners;
import org.blackhuhu.commandsystem.database.identity.DatabaseIdentityImpl;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

import static org.blackhuhu.commandsystem.database.DatabaseProtocol.*;
import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromMap;

/** 一个逻辑客户端的本地存储和 COMMON 读取桩。每个查询目标共用一条远端订阅。 */
public final class ClientDatabaseRegistryImpl extends DatabaseRegistryImpl implements ClientDatabaseRegistry {
    private record Query(String key, Map<String, ValueContainer> args) {}

    private static final class Subscription {
        final long id;
        final DirtyListeners listeners = new DirtyListeners();
        long changes;
        int pending;

        Subscription(long id) {
            this.id = id;
        }
    }

    private record Request(long id, String key, DataObject args, Subscription subscription,
                           WeakReference<DirtyMarkTransfer> target, long changes,
                           CompletableFuture<DataObject> result, long start) {}

    private final Consumer<DataObject> send;
    private final Map<Long, Request> requests = new HashMap<>();
    private final Map<Query, Subscription> byQuery = new HashMap<>();
    private final Map<Long, Subscription> subscriptions = new HashMap<>();
    private long nextId;
    private volatile Tag tag;
    private UUID player;
    private boolean connected;
    private boolean disconnected;
    private boolean closed;

    public ClientDatabaseRegistryImpl(DataCodecRegistry objects, Consumer<DataObject> send) {
        super(false, objects);
        this.send = Objects.requireNonNull(send);
    }

    /** 建立连接时先隔离尚未选定账号的请求，绑定通知可能早于登录事件。 */
    public void connect() { connect(null); }

    public synchronized void connect(UUID player) {
        if (closed) throw new IllegalStateException("客户端数据库已关闭");
        if (tag != null || connected) disconnect();
        disconnected = false;
        connected = true;
        this.player = player;
        resetLocalCache();
    }

    @Override protected synchronized DatabaseIdentityImpl bindingIdentity() {
        return localIdentity(player, tag == null ? null : tag.account());
    }

    /** 一个绑定周期始终返回同一对象。重连即使仍是同一账号和版本，也会换成新的对象。 */
    public Tag accountTag() {
        Tag current = tag;
        return current == null || current.account() == null ? null : current;
    }

    /** 仅向指令连接提供当前已接收的绑定代次。 */
    public Versions commandBinding() {
        Tag current = tag;
        return current == null ? null : new Versions(current.epoch());
    }

    @Override
    protected synchronized CompletionStage<DataObject> request(String key, DataObject args, DirtyMarkTransfer dirty) {
        if (closed || disconnected) throw new CancellationException("连接已关闭");
        if (requests.size() >= MAX_PENDING) throw new IllegalStateException("在途数据请求过多");
        if (tag != null && tag.account() == null) throw new SecurityException("玩家尚未绑定账号");
        // 订阅键及等待连接的请求不能跟着调用方后续的 put 改变。
        args = org.blackhuhu.commandsystem.util.data_object.DataObject.copyOf(args);
        Subscription sub = null;
        if (dirty != null) {
            Query query = new Query(key, args.values());
            sub = byQuery.get(query);
            if (sub == null) {
                if (subscriptions.size() >= MAX_SUBSCRIPTIONS) throw new IllegalStateException("数据订阅过多");
                sub = new Subscription(++nextId);
                subscriptions.put(sub.id, sub);
                byQuery.put(query, sub);
            }
            sub.pending++;
        }
        var request = new Request(++nextId, key, args, sub, new WeakReference<>(dirty),
                sub == null ? 0 : sub.changes, new CompletableFuture<>(), System.nanoTime());
        requests.put(request.id, request);
        try {
            if (tag != null) transmit(request);
            else if (requests.size() == 1) send.accept(fromMap(objects, Map.of("op", "hello")));
        } catch (RuntimeException failure) {
            complete(request, null, failure);
        }
        return request.result;
    }

    private void transmit(Request request) {
        if (tag.account() == null) {
            complete(request, null, new SecurityException("玩家尚未绑定账号"));
            return;
        }
        send.accept(tag.message(objects, "read", Map.of("request", request.id,
                "subscription", request.subscription == null ? 0L : request.subscription.id,
                "key", request.key, "args", request.args)));
    }

    public synchronized void receive(DataObject packet) {
        if (closed || disconnected) return;
        String op = packet.get("op").orElseThrow().toJava(String.class);
        Tag incoming = Tag.from(packet, objects);
        if ("binding".equals(op)) {
            boolean first = tag == null;
            if (!first && incoming.epoch() <= tag.epoch()) return;
            resetLocalCache();
            tag = incoming;
            if (!first) {
                reset("账号绑定已切换");
                return;
            }
            for (Request request : List.copyOf(requests.values())) {
                try {
                    transmit(request);
                } catch (RuntimeException failure) {
                    complete(request, null, failure);
                }
            }
            return;
        }
        if (!incoming.equals(tag)) return;
        if ("dirty".equals(op)) {
            Subscription sub = subscriptions.get(packet.get("subscription").orElseThrow().toJava(Long.class));
            if (sub != null) {
                sub.changes++;
                sub.listeners.markDirty();
            }
            return;
        }
        Request request = requests.get(packet.get("request").orElseThrow().toJava(Long.class));
        if (request == null) return;
        switch (op) {
            case "result" -> complete(request, packet.get("data").orElseThrow().toJava(DataObject.class), null);
            case "error" -> complete(request, null, switch (packet.get("reason").orElseThrow().toJava(String.class)) {
                case "denied" -> new SecurityException("无权读取 " + request.key);
                case "unsupported" -> new UnsupportedOperationException("不支持监听 " + request.key);
                case "timeout" -> new TimeoutException("服务端读取超时 " + request.key);
                default -> new IllegalStateException("服务端读取失败 " + request.key);
            });
            default -> throw new IllegalArgumentException("未知数据库消息 " + op);
        }
    }

    private void complete(Request request, DataObject data, Throwable failure) {
        if (!requests.remove(request.id, request)) return;
        Subscription sub = request.subscription;
        if (sub != null) {
            sub.pending--;
            DirtyMarkTransfer mark = request.target.get();
            if (failure == null && !request.result.isDone() && mark != null) {
                sub.listeners.add(mark);
                // 订阅已建立而本次读取还在途时，不能遗漏先到的变更。
                if (sub.changes != request.changes) mark.markDirty();
            }
        }
        if (failure == null) request.result.complete(data);
        else request.result.completeExceptionally(failure);
    }

    public synchronized void tick() {
        if (closed) return;
        long now = System.nanoTime();
        for (Request request : List.copyOf(requests.values())) {
            if (request.result.isDone() || now - request.start >= TIMEOUT) {
                complete(request, null, new TimeoutException("数据读取超时 " + request.key));
            }
        }
        var iterator = byQuery.values().iterator();
        while (iterator.hasNext()) {
            Subscription sub = iterator.next();
            if (sub.pending != 0 || !sub.listeners.isEmpty()) continue;
            iterator.remove();
            subscriptions.remove(sub.id);
            if (tag != null && tag.account() != null) {
                send.accept(tag.message(objects, "cancel", Map.of("subscription", sub.id)));
            }
        }
    }

    private void reset(String reason) {
        var waiting = List.copyOf(requests.values());
        requests.clear();
        byQuery.clear();
        subscriptions.clear();
        waiting.forEach(request -> request.result.completeExceptionally(new CancellationException(reason)));
    }

    /** 离开服务器时清理远端代理并切回本地缓存，保留客户端自己的模块和业务读取监听。 */
    public synchronized void disconnect() {
        if (closed) return;
        disconnected = true;
        boolean wasConnected = connected || tag != null;
        tag = null;
        player = null;
        connected = false;
        if (wasConnected) resetLocalCache();
        reset("数据库连接已断开");
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        tag = null;
        reset("数据库连接已关闭");
        super.close();
    }
}

package org.blackhuhu.commandsystem.subsystem.database.client;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.data_base_client.ClientDatabaseRegistry;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.Tag;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.DirtyListeners;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

import static org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.*;

/** 一个逻辑客户端的本地存储和 COMMON 读取桩。每个查询目标共用一条远端订阅。 */
public final class ClientDatabaseRegistryImpl extends DatabaseRegistryImpl implements ClientDatabaseRegistry {
    private record Query(String key, Map<String, DataValue> args) {}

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

    private final DataObjectCodec objects;
    private final Consumer<DataObject> send;
    private final Map<Long, Request> requests = new HashMap<>();
    private final Map<Query, Subscription> byQuery = new HashMap<>();
    private final Map<Long, Subscription> subscriptions = new HashMap<>();
    private long nextId;
    private volatile Tag tag;
    private long packVersion;
    private PackState pack;
    private boolean closed;

    public ClientDatabaseRegistryImpl(DataObjectCodec objects, Consumer<DataObject> send) {
        this.objects = Objects.requireNonNull(objects);
        this.send = Objects.requireNonNull(send);
    }

    /** 一个绑定周期始终返回同一对象。重连即使仍是同一账号和版本，也会换成新的对象。 */
    public Tag accountTag() {
        Tag current = tag;
        return current == null || current.account() == null ? null : current;
    }

    @Override
    public synchronized PackSelection packSelection() {
        if (closed || accountTag() == null) throw new SecurityException("客户端尚未绑定账号");
        if (pack == null) throw new IllegalStateException("账号尚未选择控制包");
        return pack.capture(() -> true);
    }

    @Override
    protected synchronized CompletionStage<DataObject> request(String key, DataObject args, DirtyMarkTransfer dirty) {
        if (closed) throw new CancellationException("连接已关闭");
        if (requests.size() >= MAX_PENDING) throw new IllegalStateException("在途数据请求过多");
        if (tag != null && tag.account() == null) throw new SecurityException("玩家尚未绑定账号");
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
            else if (requests.size() == 1) send.accept(objects.builder().put("op", "hello").build());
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
        send.accept(tag.message(objects, "read").put("request", request.id)
                .put("subscription", request.subscription == null ? 0L : request.subscription.id)
                .put("key", request.key).put("args", request.args).build());
    }

    public void receive(DataObject packet) {
        DirtyListeners changes;
        synchronized (this) {
            if (closed) return;
            String op = packet.getString("op");
            Tag incoming = Tag.from(packet);
            if (!"binding".equals(op)) {
                if (incoming.equals(tag)) receiveResult(packet, op);
                return;
            }
            boolean first = tag == null;
            boolean same = incoming.equals(tag);
            if (!first && !same && incoming.epoch() <= tag.epoch()) return;
            PackChoice choice = PackChoice.from(packet, incoming);
            if (same && choice.version() <= packVersion) return;
            // A → B → A 可以在两次收包之间完成。键相同而版本不同也要替换选包周期。
            changes = replacePack(choice);
            if (!same) {
                tag = incoming;
                if (first) transmitWaiting();
                else reset("账号绑定已切换");
            }
        }
        if (changes != null) changes.markDirty();
    }

    private DirtyListeners replacePack(PackChoice choice) {
        var changes = pack == null ? null : pack.retire();
        pack = choice.key() == null ? null : new PackState(choice.key());
        packVersion = choice.version();
        return changes;
    }

    private void transmitWaiting() {
        for (Request request : List.copyOf(requests.values())) {
            try {
                transmit(request);
            } catch (RuntimeException failure) {
                complete(request, null, failure);
            }
        }
    }

    private void receiveResult(DataObject packet, String op) {
        if ("dirty".equals(op)) {
            Subscription sub = subscriptions.get(packet.getLong("subscription"));
            if (sub != null) {
                sub.changes++;
                sub.listeners.markDirty();
            }
            return;
        }
        Request request = requests.get(packet.getLong("request"));
        if (request == null) return;
        switch (op) {
            case "result" -> complete(request, packet.getObject("data"), null);
            case "error" -> complete(request, null, switch (packet.getString("reason")) {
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
                send.accept(tag.message(objects, "cancel").put("subscription", sub.id).build());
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

    /** 离开服务器时撤销选包及远端代理，保留与账号无关的客户端本地存储。 */
    public void disconnect() {
        disconnect(false);
    }

    private boolean disconnect(boolean closing) {
        DirtyListeners changes;
        synchronized (this) {
            if (closed) return false;
            closed = closing;
            tag = null;
            changes = replacePack(PackChoice.NONE);
            reset(closing ? "数据库连接已关闭" : "数据库连接已断开");
        }
        if (changes != null) changes.markDirty();
        return true;
    }

    @Override
    public void close() {
        if (disconnect(true)) super.close();
    }
}

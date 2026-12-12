package org.blackhuhu.commandsystem.subsystem.database.server;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.Tag;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.*;

/** 每条玩家连接一个接收桩。只在服务端主线程处理消息和发送结果，异步读取无需阻塞 tick。 */
public final class DatabaseSession implements AutoCloseable {
    private static final class Subscription {
        final String key;
        final DataObject args;
        final DirtyMarkTransfer dirty = new DirtyMarkTransfer();
        final AtomicBoolean connected = new AtomicBoolean(true);
        int pending;
        boolean active;

        Subscription(String key, DataObject args) {
            this.key = key;
            this.args = args;
        }
    }

    private record Request(long id, long watch, Subscription subscription, CompletableFuture<DataObject> result,
                           long start) {}

    private final ServerDatabaseRegistryImpl database;
    private final UUID player;
    private final DataObjectCodec objects;
    private final Consumer<DataObject> send;
    private final Map<Long, Subscription> subscriptions = new HashMap<>();
    private final Map<Long, Request> requests = new HashMap<>();
    private ServerDatabaseRegistryImpl.Binding binding;
    private Tag tag;
    private PackChoice pack;
    private final AtomicBoolean connected = new AtomicBoolean(true);

    public DatabaseSession(ServerDatabaseRegistryImpl database, UUID player, DataObjectCodec objects,
                           Consumer<DataObject> send) {
        this.database = Objects.requireNonNull(database);
        this.player = Objects.requireNonNull(player);
        this.objects = Objects.requireNonNull(objects);
        this.send = Objects.requireNonNull(send);
    }

    private boolean refreshBinding() {
        var current = database.sessionState(player);
        if (!current.binding().equals(binding)) {
            reset();
            binding = current.binding();
            tag = new Tag(binding.account(), binding.epoch());
        } else if (current.pack().equals(pack)) {
            return false;
        }
        // 选包变化不改变账号绑定，普通 COMMON 请求和订阅继续使用原标签。
        pack = current.pack();
        try {
            send.accept(pack.binding(objects, tag));
        } catch (RuntimeException failure) {
            // 下次 tick 重试，包括换号后两个账号恰好选包与版本均相同的情况。
            pack = null;
            throw failure;
        }
        return true;
    }

    public void receive(DataObject packet) {
        if (!connected.get()) return;
        boolean announced = refreshBinding();
        long id = 0;
        try {
            String op = packet.getString("op");
            if ("hello".equals(op)) {
                if (!announced) send.accept(pack.binding(objects, tag));
                return;
            }
            if (!tag.equals(Tag.from(packet))) return;
            if ("cancel".equals(op)) {
                long watch = packet.getLong("subscription");
                Subscription removed = subscriptions.remove(watch);
                if (removed != null) {
                    removed.connected.set(false);
                    requests.values().removeIf(request -> request.subscription == removed);
                }
                return;
            }
            if (!"read".equals(op)) return;
            id = packet.getLong("request");
            if (id <= 0 || requests.containsKey(id)) return;
            String key = packet.getString("key");
            if (binding.account() == null || !database.isCommon(key)) {
                reject(id, "denied");
                return;
            }
            long watch = packet.getLong("subscription");
            if (watch < 0 || requests.size() >= MAX_PENDING) {
                reject(id, "invalid");
                return;
            }
            DataObject args = packet.getObject("args");
            Subscription sub = null;
            if (watch != 0) {
                if (!database.supportsWatch(key)) {
                    reject(id, "unsupported");
                    return;
                }
                sub = subscriptions.get(watch);
                if (sub == null) {
                    if (subscriptions.size() >= MAX_SUBSCRIPTIONS) {
                        reject(id, "limit");
                        return;
                    }
                    sub = new Subscription(key, args);
                    subscriptions.put(watch, sub);
                } else if (!key.equals(sub.key) || !args.values().equals(sub.args.values())) {
                    reject(id, "invalid");
                    return;
                }
                sub.pending++;
            }
            // 只捕获有效位，存储层的弱监听不能通过绑定反过来持有整个连接或订阅。
            AtomicBoolean alive = sub == null ? connected : sub.connected;
            var result = database.bound(binding, alive::get).read(key, args, sub == null ? null : sub.dirty);
            requests.put(id, new Request(id, watch, sub, result.toCompletableFuture(), System.nanoTime()));
        } catch (IllegalArgumentException | java.util.NoSuchElementException | ArithmeticException malformed) {
            if (id > 0) reject(id, "invalid");
        }
    }

    /** 同一连接的其他数据库投影只能跟随已经发给客户端的绑定。 */
    public Tag announcedTag() {
        return connected.get() && pack != null && tag.account() != null ? tag : null;
    }

    public void tick() {
        if (!connected.get()) return;
        refreshBinding();
        if (binding.account() == null) return;
        long now = System.nanoTime();
        var iterator = requests.values().iterator();
        while (iterator.hasNext()) {
            Request request = iterator.next();
            if (!request.result.isDone() && now - request.start < TIMEOUT) continue;
            iterator.remove();
            if (!binding.equals(database.current(player))) {
                refreshBinding();
                return;
            }
            finish(request);
        }
        for (var item : subscriptions.entrySet()) {
            Subscription sub = item.getValue();
            if (!sub.active || !sub.dirty.markClean()) continue;
            if (!binding.equals(database.current(player))) {
                refreshBinding();
                return;
            }
            if (database.isCommon(sub.key)) {
                send.accept(tag.message(objects, "dirty").put("subscription", item.getKey()).build());
            }
        }
    }

    private void finish(Request request) {
        Subscription sub = request.subscription;
        try {
            if (!request.result.isDone()) {
                reject(request.id, "timeout");
                return;
            }
            DataObject data = request.result.join();
            send.accept(tag.message(objects, "result").put("request", request.id).put("data", data).build());
            if (sub != null) sub.active = true;
        } catch (RuntimeException failure) {
            Throwable cause = failure instanceof CompletionException ? failure.getCause() : failure;
            reject(request.id, cause instanceof SecurityException ? "denied" : "failed");
        } finally {
            if (sub != null && --sub.pending == 0 && !sub.active) {
                sub.connected.set(false);
                subscriptions.remove(request.watch, sub);
            }
        }
    }

    private void reject(long request, String reason) {
        send.accept(tag.message(objects, "error").put("request", request).put("reason", reason).build());
    }

    private void reset() {
        subscriptions.values().forEach(sub -> sub.connected.set(false));
        requests.clear();
        subscriptions.clear();
    }

    @Override
    public void close() {
        connected.set(false);
        reset();
    }
}

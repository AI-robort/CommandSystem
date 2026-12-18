package org.blackhuhu.commandsystem.database.server;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.database.DatabaseProtocol.Tag;
import org.blackhuhu.commandsystem.database.DatabaseProtocol.Versions;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static org.blackhuhu.commandsystem.database.DatabaseProtocol.*;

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
            this.args = org.blackhuhu.commandsystem.util.data_object.DataObject.copyOf(args);
        }
    }

    private record Request(long id, long watch, Subscription subscription, CompletableFuture<DataObject> result,
                           long start) {}

    private final ServerDatabaseRegistryImpl database;
    private final UUID player;
    private final DataCodecRegistry objects;
    private final Consumer<DataObject> send;
    private final Map<Long, Subscription> subscriptions = new HashMap<>();
    private final Map<Long, Request> requests = new HashMap<>();
    private ServerDatabaseRegistryImpl.Binding binding;
    private Tag tag;
    private final AtomicBoolean connected = new AtomicBoolean(true);

    public DatabaseSession(ServerDatabaseRegistryImpl database, UUID player, DataCodecRegistry objects,
                           Consumer<DataObject> send) {
        this.database = Objects.requireNonNull(database);
        this.player = Objects.requireNonNull(player);
        this.objects = Objects.requireNonNull(objects);
        this.send = Objects.requireNonNull(send);
    }

    private boolean refreshBinding() {
        var current = database.current(player);
        if (current.equals(binding)) return false;
        reset();
        tag = null;
        var next = new Tag(current.account(), current.epoch());
        send.accept(next.message(objects, "binding", Map.of()));
        binding = current;
        tag = next;
        return true;
    }

    public void receive(DataObject packet) {
        if (!connected.get()) return;
        boolean announced = refreshBinding();
        long id = 0;
        try {
            String op = packet.get("op").orElseThrow().toJava(String.class);
            if ("hello".equals(op)) {
                if (!announced) send.accept(tag.message(objects, "binding", Map.of()));
                return;
            }
            if (!tag.equals(Tag.from(packet, objects))) return;
            if ("cancel".equals(op)) {
                long watch = packet.get("subscription").orElseThrow().toJava(Long.class);
                Subscription removed = subscriptions.remove(watch);
                if (removed != null) {
                    removed.connected.set(false);
                    requests.values().removeIf(request -> request.subscription == removed);
                }
                return;
            }
            if (!"read".equals(op)) return;
            id = packet.get("request").orElseThrow().toJava(Long.class);
            if (id <= 0 || requests.containsKey(id)) return;
            String key = packet.get("key").orElseThrow().toJava(String.class);
            if (binding.account() == null || !database.isCommon(key)) {
                reject(id, "denied");
                return;
            }
            long watch = packet.get("subscription").orElseThrow().toJava(Long.class);
            if (watch < 0 || requests.size() >= MAX_PENDING) {
                reject(id, "invalid");
                return;
            }
            DataObject args = packet.get("args").orElseThrow().toJava(DataObject.class);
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
            var result = database.readCommon(binding, alive::get, key, args, sub == null ? null : sub.dirty);
            requests.put(id, new Request(id, watch, sub, result.toCompletableFuture(), System.nanoTime()));
        } catch (IllegalArgumentException | java.util.NoSuchElementException | ArithmeticException malformed) {
            if (id > 0) reject(id, "invalid");
        }
    }

    /** 同一连接的其他数据库投影只能跟随已经发给客户端的绑定。 */
    public Versions commandBinding() {
        if (!connected.get() || tag == null) return null;
        return database.current(player).equals(binding) ? new Versions(tag.epoch()) : null;
    }

    public Tag announcedTag() {
        return connected.get() && tag != null && tag.account() != null ? tag : null;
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
                send.accept(tag.message(objects, "dirty", Map.of("subscription", item.getKey())));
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
            send.accept(tag.message(objects, "result", Map.of("request", request.id, "data", data)));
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
        send.accept(tag.message(objects, "error", Map.of("request", request, "reason", reason)));
    }

    private void reset() {
        subscriptions.values().forEach(sub -> sub.connected.set(false));
        requests.clear();
        subscriptions.clear();
    }

    @Override
    public void close() {
        if (!connected.getAndSet(false)) return;
        reset();
    }
}

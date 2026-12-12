package org.blackhuhu.commandsystem.subsystem.database.cache;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCache.Artifact;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCache.Key;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCache.Published;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheType.Definition;
import org.blackhuhu.commandsystem.subsystem.database.cache.ResourceCacheRegistryImpl.Receiving;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;

/** 每个数据库连接独立协商已登记的公开方向。私有写入方法永远不出现在这张清单里。 */
public final class CachePeer implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(CachePeer.class);
    private static final int LIMIT = 4096;
    private static final int PARALLEL = 4;
    private static final int REQUEST_TIMEOUT_TICKS = 600;
    private final ResourceCacheRuntime runtime;
    private final UUID player;
    private final Consumer<DataObject> send;
    private final Set<Definition> accepted = new HashSet<>();
    private final Map<Key, Offer> announced = new HashMap<>();
    private final Map<Key, Incoming> incoming = new LinkedHashMap<>();
    private boolean started;
    private long serial;
    private long received;
    private volatile boolean closed;

    private static final class Offer {
        final long serial;
        final Artifact ref;
        boolean requested;
        CompletableFuture<byte[]> bytes;

        Offer(long serial, Artifact ref) { this.serial = serial; this.ref = ref; }
    }

    private static final class Incoming {
        final long serial;
        final Artifact ref;
        final Key key;
        final Receiving<?> receiver;
        volatile boolean live = true;
        boolean requested;
        int waitingTicks;
        boolean done;
        CompletableFuture<Published<?>> load;

        Incoming(long serial, Artifact ref, Key key, Receiving<?> receiver) {
            this.serial = serial;
            this.ref = ref;
            this.key = key;
            this.receiver = receiver;
        }
    }

    CachePeer(ResourceCacheRuntime runtime, UUID player, Consumer<DataObject> send) {
        this.runtime = runtime;
        this.player = player;
        this.send = send;
    }

    private DataObject.Builder message(String op, Key key, long version) {
        return runtime.codec.builder().put("op", "cache." + op).put("type", key.type())
                .put("id", key.id()).put("serial", version);
    }

    /** 握手只允许对端启用本端确实已登记的公开发送方向。 */
    public void tick() {
        if (closed || !runtime.active()) return;
        if (!started) {
            started = true;
            for (var reader : runtime.registry.receivers().values()) {
                if (reader.from() != reader.to()) {
                    send.accept(runtime.codec.builder().put("op", "cache.accept").put("type", reader.definition().type())
                            .put("version", reader.definition().formatVersion()).build());
                }
            }
        }
        if (!accepted.isEmpty()) offer();
        if (!incoming.isEmpty()) load();
    }

    private void offer() {
        var outgoing = runtime.outgoing();
        announced.keySet().removeIf(key -> {
            if (outgoing.containsKey(key)) return false;
            send.accept(message("remove", key, ++serial).build());
            return true;
        });
        boolean busy = false;
        for (var product : outgoing.values()) {
            var key = product.key();
            var ref = product.memo().artifact();
            if (!accepted.contains(ref.format()) || key.id().length() > 1024) continue;
            Offer offer = announced.get(key);
            if (offer == null || !offer.ref.equals(ref)) {
                if (offer == null && announced.size() >= LIMIT) continue;
                announced.put(key, new Offer(++serial, ref));
                send.accept(message("offer", key, serial).put("version", ref.format().formatVersion())
                        .put("hash", ref.sha256()).put("size", ref.sizeBytes()).build());
            } else if (offer.requested && !busy) {
                busy = true;
                if (offer.bytes == null) {
                    offer.bytes = runtime.submit(() -> {
                        try (var in = product.store().open(ref).orElseThrow(() -> new IOException("缺少已登记成品"))) {
                            return in.readAllBytes();
                        }
                    });
                } else if (offer.bytes.isDone()) {
                    try {
                        send.accept(message("content", key, offer.serial).put("bytes", offer.bytes.join()).build());
                    } catch (CompletionException failure) {
                        LOGGER.warn("缓存正文读取失败 {}", key, failure.getCause());
                        announced.remove(key);
                        runtime.refresh();
                    }
                    offer.requested = false;
                    offer.bytes = null;
                }
            }
        }
    }

    public void receive(DataObject packet) {
        if (closed || !runtime.active()) return;
        try {
            String op = packet.getString("op");
            String type = packet.getString("type");
            if (type.isBlank() || type.length() > 1024) return;
            if ("cache.accept".equals(op)) {
                var format = new Definition(type, packet.getInt("version"));
                for (var rule : runtime.registry.senders()) {
                    if (rule.from() != rule.to() && rule.definition().equals(format)) accepted.add(format);
                }
                return;
            }
            var key = new Key(type, packet.getString("id"));
            long number = packet.getLong("serial");
            if (key.id().isBlank() || key.id().length() > 1024 || number <= 0) return;
            if ("cache.request".equals(op)) {
                var offer = announced.get(key);
                if (offer != null && offer.serial == number) offer.requested = true;
                return;
            }
            if ("cache.content".equals(op)) {
                var item = incoming.get(key);
                if (item == null || !item.requested || item.load != null || item.done || item.serial != number) return;
                byte[] bytes = packet.get("bytes", byte[].class);
                if (bytes.length != item.ref.sizeBytes()) {
                    item.done = true;
                    return;
                }
                item.load = runtime.submit(() -> commit(item, bytes));
                return;
            }
            if (number <= received) return;
            if ("cache.remove".equals(op)) {
                Incoming old = incoming.remove(key);
                if (old == null) return;
                old.live = false;
                runtime.publish(old.key, null);
            } else if ("cache.offer".equals(op)) {
                var format = new Definition(type, packet.getInt("version"));
                var target = runtime.registry.receiver(format);
                if (target == null || target.from() == target.to()) return;
                var ref = new Artifact(format, packet.getString("hash"), packet.getLong("size"));
                if (ref.sizeBytes() < 0 || ref.sizeBytes() > Math.min(8 << 20, runtime.codec.limits().valueBytes())
                        || !ref.sha256().matches("[0-9a-f]{64}") || incoming.size() >= LIMIT && !incoming.containsKey(key)) return;
                var actual = player == null ? key : new Key(type, player + "/" + key.id());
                var old = incoming.put(key, new Incoming(number, ref, actual, target));
                if (old != null) old.live = false;
            } else return;
            received = number;
        } catch (IllegalArgumentException | ArithmeticException | java.util.NoSuchElementException malformed) {
            // 非法声明不能创建新类型、覆盖磁盘条目或获取其他连接的正文。
        }
    }

    private void load() {
        int active = 0;
        for (var item : incoming.values()) {
            if (item.done) continue;
            // 只对已发出的网络请求计时，慢盘或后台解码不消耗等待时间。
            if (item.requested && item.load == null && ++item.waitingTicks >= REQUEST_TIMEOUT_TICKS) {
                item.done = true;
                continue;
            }
            if (item.requested || item.load != null) active++;
        }
        for (var entry : incoming.entrySet()) {
            var item = entry.getValue();
            if (item.done) continue;
            if (item.load == null) {
                if (!item.requested && active < PARALLEL) {
                    active++;
                    item.load = runtime.submit(() -> restore(item));
                }
                continue;
            }
            if (!item.load.isDone()) continue;
            try {
                var loaded = item.load.join();
                if (loaded != null) {
                    runtime.publish(item.key, loaded);
                    item.done = true;
                }
            } catch (CompletionException failure) {
                if (item.requested) {
                    item.done = true;
                    LOGGER.warn("缓存成品装载失败 {}", item.key, failure.getCause());
                }
            }
            item.load = null;
            if (!item.done) {
                item.requested = true;
                send.accept(message("request", entry.getKey(), item.serial).build());
            }
        }
    }

    private Published<?> restore(Incoming item) throws IOException {
        if (closed || !item.live) return null;
        var store = item.receiver.store();
        // 入站内容必须已由同一类型和来源实例校验过，不允许远端凭任意摘要读取本地字节。
        var memo = store.lookup(item.key.id()).orElse(null);
        if (memo == null || !memo.artifact().equals(item.ref)) return null;
        try (var stream = store.open(item.ref).orElse(null)) {
            return stream == null ? null : ResourceCacheRuntime.decode(item.receiver, item.key, item.ref, stream);
        }
    }

    private Published<?> commit(Incoming item, byte[] bytes) throws IOException {
        if (closed || !item.live || !ResourceCacheRuntime.artifact(item.ref.format(), bytes).equals(item.ref)) {
            throw new IOException("缓存内容已过期或摘要不符");
        }
        var decoded = ResourceCacheRuntime.decode(item.receiver, item.key, item.ref, new ByteArrayInputStream(bytes));
        item.receiver.store().write(item.key.id(), runtime.codec.builder().build(), out -> {
            out.write(bytes);
            if (closed || !item.live) throw new IOException("缓存传输已撤销");
        });
        return decoded;
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        runtime.disconnected(player, this);
        incoming.values().forEach(item -> {
            item.live = false;
            runtime.publish(item.key, null);
        });
        incoming.clear();
        announced.clear();
        accepted.clear();
    }
}

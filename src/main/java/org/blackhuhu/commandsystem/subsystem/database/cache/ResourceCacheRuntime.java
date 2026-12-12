package org.blackhuhu.commandsystem.subsystem.database.cache;

import com.google.common.hash.Hashing;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCache.Artifact;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCache.Key;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCache.Published;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheType.Definition;
import org.blackhuhu.commandsystem.subsystem.database.cache.ResourceCacheRegistryImpl.Receiving;
import org.blackhuhu.commandsystem.util.Side;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** 下属注册表、工作队列和发布快照的生命周期均与数据库主表一致。 */
public final class ResourceCacheRuntime implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(ResourceCacheRuntime.class);
    final ResourceCacheRegistryImpl registry;
    final DataObjectCodec codec;
    private final CacheBatch batch;
    private final ExecutorService worker;
    private final Map<Key, WeakHashMap<DirtyMarkTransfer, BooleanSupplier>> watchers = new HashMap<>();
    private final Map<Key, Published<?>> remote = new HashMap<>();
    private final Map<UUID, CachePeer> connections = new HashMap<>();
    private Map<Key, Published<?>> local = Map.of();
    private Map<Key, CacheBatch.Product> outgoing = Map.of();
    private CompletableFuture<CacheBatch.Snapshot> pending;
    private boolean attached;
    private boolean watched;
    private int ticks;

    public ResourceCacheRuntime(Path root, ResourceCacheRegistryImpl registry, DataObjectCodec codec) {
        this.registry = registry;
        this.codec = codec;
        batch = new CacheBatch(root, registry, codec);
        worker = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon(true)
                .name("CommandSystem-Cache-" + registry.side()).factory());
    }

    public synchronized void attach() {
        if (attached) throw new IllegalStateException("缓存运行时不能跨数据库复用");
        attached = true;
    }

    /** 所有宿主私有存储登记完毕后再启动，此前不扫描文件。 */
    public void start() {
        registry.freeze();
        watched = registry.senders().stream().anyMatch(ResourceCacheRegistryImpl.Sending::watchChanges);
        refresh();
    }

    public boolean active() { return registry.active(); }

    public synchronized CachePeer connect(UUID player, Consumer<DataObject> send) {
        if (!active()) throw new IllegalStateException("缓存运行时尚未启动或已关闭");
        if ((registry.side() == Side.SERVER) != (player != null)) throw new IllegalArgumentException("错误的缓存连接身份");
        // 重连可能先于旧连接的登出事件。必须先收回旧授权，旧连接也不能再撤回新连接的成品。
        var peer = new CachePeer(this, player, Objects.requireNonNull(send));
        var prior = connections.put(player, peer);
        if (prior != null) prior.close();
        return peer;
    }

    synchronized void disconnected(UUID player, CachePeer peer) {
        connections.remove(player, peer);
    }

    <T> CompletableFuture<T> submit(Callable<T> task) {
        return CompletableFuture.supplyAsync(() -> {
            if (!active()) throw new IllegalStateException("缓存已关闭");
            try {
                return task.call();
            } catch (Exception error) {
                throw new CompletionException(error);
            }
        }, worker);
    }

    /** 启动、文件轮询和资源重载共用同一条队列，不堆积慢盘上的重复检查。 */
    public synchronized void refresh() {
        if (active() && pending == null && !registry.senders().isEmpty()) pending = submit(batch::run);
    }

    public synchronized void tick() {
        if (!active()) return;
        if (pending != null && pending.isDone()) {
            try {
                var snapshot = pending.join();
                var old = local;
                local = snapshot.local();
                outgoing = snapshot.outgoing();
                var keys = new HashSet<>(old.keySet());
                keys.addAll(local.keySet());
                keys.forEach(key -> changed(key, old.get(key), local.get(key)));
            } catch (CompletionException failure) {
                LOGGER.warn("缓存扫描失败，保留上轮成品", failure.getCause());
            } finally {
                pending = null;
            }
        }
        if (++ticks >= 20) {
            ticks = 0;
            watchers.values().removeIf(group -> {
                group.values().removeIf(valid -> !valid.getAsBoolean());
                return group.isEmpty();
            });
            if (watched) refresh();
        }
    }

    synchronized Map<Key, CacheBatch.Product> outgoing() { return outgoing; }

    synchronized void publish(Key key, Published<?> item) {
        if (!active()) return;
        var old = item == null ? remote.remove(key) : remote.put(key, item);
        changed(key, old, item);
    }

    private void changed(Key key, Published<?> old, Published<?> item) {
        if (old == item || old != null && item != null && old.artifact().equals(item.artifact())) return;
        var group = watchers.get(key);
        if (group != null) group.forEach((mark, valid) -> {
            if (valid.getAsBoolean()) mark.markDirty();
        });
    }

    synchronized <T> Optional<Published<T>> current(Key key, Class<T> type, DirtyMarkTransfer mark,
                                                   UUID player, BooleanSupplier valid) {
        Objects.requireNonNull(type);
        if (key.type().isBlank() || key.id().isBlank()) throw new IllegalArgumentException("缓存键不能为空");
        var reader = registry.receiver(key.type());
        if (reader == null || reader.type() != type) throw new IllegalArgumentException("未登记该缓存类型 " + key.type());
        boolean internal = reader.from() == reader.to();
        if (!valid.getAsBoolean() || !internal && registry.side() == Side.SERVER
                && (player == null || !key.id().startsWith(player + "/"))) return Optional.empty();
        if (mark != null) watchers.computeIfAbsent(key, ignored -> new WeakHashMap<>()).put(mark, valid);
        var item = (internal ? local : remote).get(key);
        if (item == null) return Optional.empty();
        return Optional.of(new Published<>(key, item.artifact(), item.fields(), type.cast(item.value())));
    }

    static Artifact artifact(Definition format, byte[] bytes) {
        return new Artifact(format, Hashing.sha256().hashBytes(bytes).toString(), bytes.length);
    }

    static <T> Published<T> decode(Receiving<T> receiver, Key key, Artifact artifact, InputStream stream) throws IOException {
        if (!receiver.definition().equals(artifact.format())) throw new IOException("成品格式不匹配");
        var loaded = receiver.reader().load(key, stream);
        if (loaded == null || loaded.fields() == null || !receiver.type().isInstance(loaded.value())) {
            throw new IOException("成品读取器返回无效数据 " + key);
        }
        return new Published<>(key, artifact, loaded.fields(), loaded.value());
    }

    @Override public synchronized void close() {
        registry.close();
        new HashSet<>(connections.values()).forEach(CachePeer::close);
        worker.shutdownNow();
        if (pending != null) pending.cancel(false);
        pending = null;
        local = Map.of();
        outgoing = Map.of();
        remote.clear();
        watchers.clear();
    }
}

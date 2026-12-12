package org.blackhuhu.commandsystem.subsystem.database.cache;

import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheRegistry;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheStore;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheType;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheType.Definition;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheType.Reader;
import org.blackhuhu.commandsystem.util.Side;

import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/** 每个数据库主表一份。装配期间只登记规则，冻结后后台任务共享本端索引。 */
public final class ResourceCacheRegistryImpl implements ResourceCacheRegistry, AutoCloseable {
    public record Sending(StoreInfo info, Pattern paths, ResourceCacheType task, boolean watchChanges,
                          ResourceCacheStore store) {
        public Side from() { return info.from(); }
        public Side to() { return info.to(); }
        public Definition definition() { return info.definition(); }
    }

    public record Receiving<T>(StoreInfo info, Class<T> type, Reader<T> reader, ResourceCacheStore store) {
        public Side from() { return info.from(); }
        public Side to() { return info.to(); }
        public Definition definition() { return info.definition(); }
    }

    private enum State { OPEN, ACTIVE, CLOSED }
    private record Destination(Side to, String type) {}
    private record Route(Side from, Side to, Definition definition) {}
    private record Storage(StoreInfo info, boolean privateStore, ResourceCacheStore store) {}

    private final Side side;
    private final Path directory;
    private final DataObjectCodec codec;
    private final Map<Destination, Sending> outbound = new LinkedHashMap<>();
    private final Map<Definition, Receiving<?>> inbound = new LinkedHashMap<>();
    private final Map<String, Receiving<?>> byType = new LinkedHashMap<>();
    private final Map<Route, Storage> stores = new LinkedHashMap<>();
    private final BooleanSupplier live = this::active;
    private List<Sending> senders;
    private volatile State state = State.OPEN;

    public ResourceCacheRegistryImpl(Side side, Path root, DataObjectCodec codec) {
        this.side = endpoint(side);
        this.directory = root.resolve("cache").resolve(side == Side.SERVER ? "server" : "client");
        this.codec = Objects.requireNonNull(codec);
    }

    public Side side() { return side; }
    public boolean active() { return state == State.ACTIVE; }

    /** 方向与版本由自动注册桥固定，调用方只能提交入口规则。 */
    public Sender senderPort(Side to, String provider, String version, boolean watchChanges) {
        requireOpen();
        endpoint(to);
        return (paths, task) -> {
            requireOpen();
            addSender(new StoreInfo(task.definition(), side, to, provider, version), paths, task, watchChanges);
        };
    }

    public Receiver receiverPort(Side from, String provider, String version) {
        requireOpen();
        endpoint(from);
        return new Receiver() {
            @Override
            public <T> void registerReceiver(Definition definition, Class<T> type, Reader<T> reader) {
                addReceiver(new StoreInfo(definition, from, side, provider, version), type, reader);
            }
        };
    }

    private synchronized void addSender(StoreInfo info, Pattern paths, ResourceCacheType task, boolean watchChanges) {
        requireOpen();
        validate(info);
        Objects.requireNonNull(paths);
        var key = new Destination(info.to(), info.definition().type());
        if (outbound.containsKey(key)) throw new IllegalArgumentException("重复的缓存发送类型 " + key);
        outbound.put(key, new Sending(info, paths, task, watchChanges, storage(info, false)));
    }

    private synchronized <T> void addReceiver(StoreInfo info, Class<T> type, Reader<T> reader) {
        requireOpen();
        validate(info);
        Objects.requireNonNull(reader);
        if (type == null || type.isPrimitive()) throw new IllegalArgumentException("缓存读取器须声明对象类型");
        var definition = info.definition();
        var existing = byType.get(definition.type());
        if (inbound.containsKey(definition) || existing != null && (existing.from() != info.from() || existing.type() != type)) {
            throw new IllegalArgumentException("重复或不兼容的缓存接收类型 " + definition);
        }
        var receiving = new Receiving<>(info, type, reader, storage(info, false));
        inbound.put(definition, receiving);
        byType.putIfAbsent(definition.type(), receiving);
    }

    @Override
    public synchronized ResourceCacheStore registerStore(StoreInfo info) {
        requireOpen();
        validate(info);
        return storage(info, true);
    }

    private ResourceCacheStore storage(StoreInfo info, boolean privateStore) {
        var route = new Route(info.from(), info.to(), info.definition());
        var existing = stores.get(route);
        if (existing != null) {
            // 只有本地同一声明的发送器和读取器共用一份索引。
            if (!privateStore && !existing.privateStore() && info.from() == info.to() && info.equals(existing.info())) {
                return existing.store();
            }
            throw new IllegalArgumentException("缓存存储登记冲突 " + route);
        }
        var store = new DiskCacheStore(directory, info, codec, live);
        stores.put(route, new Storage(info, privateStore, store));
        return store;
    }

    @Override
    public synchronized void freeze() {
        if (active()) return;
        requireOpen();
        for (var sending : outbound.values()) {
            if (sending.to() != side) continue;
            var receiving = inbound.get(sending.definition());
            if (receiving == null || receiving.store() != sending.store()) {
                throw new IllegalStateException("本地缓存缺少匹配的读取器 " + sending.info());
            }
        }
        for (var receiving : inbound.values()) {
            if (receiving.from() != side) continue;
            var sending = outbound.get(new Destination(side, receiving.definition().type()));
            if (sending == null || receiving.store() != sending.store()) {
                throw new IllegalStateException("本地缓存缺少匹配的发送器 " + receiving.info());
            }
        }
        senders = List.copyOf(outbound.values());
        state = State.ACTIVE;
    }

    public List<Sending> senders() { requireActive(); return senders; }
    public Map<Definition, Receiving<?>> receivers() { requireActive(); return Collections.unmodifiableMap(inbound); }
    public Sending sender(Side to, String type) { requireActive(); return outbound.get(new Destination(to, type)); }
    public Receiving<?> receiver(Definition definition) { requireActive(); return inbound.get(definition); }

    /** 按类型仅用于核对来源方向与结果类型。解码须用完整 Definition 查找。 */
    public Receiving<?> receiver(String type) { requireActive(); return byType.get(type); }

    public ResourceCacheStore store(StoreInfo info) {
        requireActive();
        var storage = stores.get(new Route(info.from(), info.to(), info.definition()));
        return storage != null && info.equals(storage.info()) ? storage.store() : null;
    }

    @Override
    public synchronized void close() {
        // 与所有 DiskCacheStore 的原子提交共用屏障，关闭返回后不能再替换索引。
        synchronized (live) {
            state = State.CLOSED;
        }
    }

    private void requireOpen() {
        if (state != State.OPEN) throw new IllegalStateException("缓存注册表已冻结或关闭");
    }

    private void requireActive() {
        if (!active()) throw new IllegalStateException("缓存注册表尚未冻结或已关闭");
    }

    private static Side endpoint(Side side) {
        if (side != Side.CLIENT && side != Side.SERVER) throw new IllegalArgumentException("缓存方向必须指定逻辑端");
        return side;
    }

    private void validate(StoreInfo info) {
        if (info == null || info.definition() == null || info.definition().type() == null || info.definition().type().isBlank()
                || info.definition().formatVersion() <= 0 || info.provider() == null || info.provider().isBlank()
                || info.implementationVersion() == null || info.implementationVersion().isBlank()) {
            throw new IllegalArgumentException("无效的缓存存储声明 " + info);
        }
        endpoint(info.from());
        endpoint(info.to());
        if (info.from() != side && info.to() != side) throw new IllegalArgumentException("本端未参与缓存方向 " + info);
    }
}

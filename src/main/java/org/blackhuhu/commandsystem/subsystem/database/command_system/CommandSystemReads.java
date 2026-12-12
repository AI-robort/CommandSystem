package org.blackhuhu.commandsystem.subsystem.database.command_system;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCache;
import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackData;
import org.blackhuhu.commandsystem.api.database.file_web.FileWeb;
import org.blackhuhu.commandsystem.api.database.file_web.WebNode;
import org.blackhuhu.commandsystem.subsystem.database.command_system.CommandSystemDataRegistryImpl.Route;
import org.blackhuhu.commandsystem.subsystem.database.control_pack.ControlPackRuntime;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;

/** 按已冻结的业务键分派。只有外部数据需要协调两个来源，选包和私有缓存由控制包自己处理。 */
public final class CommandSystemReads implements AutoCloseable {
    private record Query(DatabaseRegistry database, String key, String id) {}
    private record Root(FileWeb files, WebNode<DataObject> node) {
        void release() { files.releaseRoot(node); }
    }
    private record PublishedFields(ResourceCache cache, ResourceCache.Key key, Class<?> type) {
        DataObject current(DirtyMarkTransfer mark) {
            return cache.current(key, type, mark).map(ResourceCache.Published::fields).orElse(null);
        }
    }

    private final CommandSystemDataRegistryImpl registry;
    private final ControlPackRuntime packs;
    private final Map<Query, List<Watch>> watches = new HashMap<>();
    private volatile boolean closed;

    public CommandSystemReads(CommandSystemDataRegistryImpl registry, ControlPackRuntime packs) {
        this.registry = registry;
        this.packs = packs;
    }

    public CompletionStage<DataObject> read(DatabaseRegistry database, UUID player, BooleanSupplier valid,
                                            DataObject args, DirtyMarkTransfer dirty) {
        try {
            check(valid);
            if (!args.values().containsKey("key")) throw new IllegalArgumentException("缺少业务键");
            String key = args.getString("key");
            if (key.isBlank()) throw new IllegalArgumentException("空业务键");
            var route = registry.route(key);
            boolean multiple = route != null && route.type() != null && route.fixed() == null;
            if (args.values().size() != (multiple ? 2 : 1) || multiple && !args.values().containsKey("id")) {
                throw new IllegalArgumentException("业务请求字段错误 " + key);
            }
            String id = multiple ? args.getString("id") : null;
            if (multiple && id.isBlank()) throw new IllegalArgumentException("空缓存实例标识");
            if (route == null) {
                if (!packs.registry().methods().containsKey(key)) throw new IllegalArgumentException("未登记业务键 " + key);
                // 原始监听直接交给控制包，以保留选包失效时的最后一次通知。
                return database.read(ControlPackData.READ, args, dirty).thenApply(value -> {
                    check(valid);
                    return value;
                });
            }
            var query = new Query(database, key, id);
            return packs.submit(() -> external(query, route, player, valid, dirty));
        } catch (RuntimeException failure) {
            return CompletableFuture.failedFuture(failure);
        }
    }

    private void check(BooleanSupplier valid) {
        if (closed) throw new IllegalStateException("通用读取已关闭");
        if (!valid.getAsBoolean()) throw new SecurityException("业务请求已失效");
    }

    private static PublishedFields fields(Query query, Route route, UUID player) {
        if (route.reader() == null) return null;
        String id = route.fixed() == null ? query.id : route.fixed().id();
        if (route.reader().from() == Side.CLIENT && route.reader().to() == Side.SERVER) {
            if (player == null) throw new SecurityException("未绑定上传来源");
            id = player + "/" + id;
        }
        var cache = query.database.get(ResourceCache.KEY, ResourceCache.class).orElseThrow();
        return new PublishedFields(cache, new ResourceCache.Key(route.type(), id), route.reader().type());
    }

    private DataObject external(Query query, Route route, UUID player, BooleanSupplier valid,
                                DirtyMarkTransfer dirty) throws IOException {
        check(valid);
        var preferred = fields(query, route, player);
        var watch = dirty == null ? null : new Watch(dirty, valid, preferred);
        Root root = null;
        try {
            var cached = current(preferred, watch);
            DataObject data = cached;
            if (cached == null) {
                if (route.path() == null) throw new IllegalStateException("缓存尚未发布 " + query.key);
                check(valid);
                var files = query.database.get(FileWeb.KEY, FileWeb.class).orElseThrow();
                IOException failed = null;
                try {
                    root = new Root(files, files.retainRoot(route.path(), DataObject.class));
                    data = root.node.read(watch == null ? null : watch.fileMark.source()).data();
                } catch (IOException error) {
                    failed = error;
                }
                // 解析期间可能已有新成品，即使文件读取失败也应优先交付该成品。
                cached = current(preferred, watch);
                if (cached != null) data = cached;
                else if (failed != null) throw failed;
            }
            check(valid);
            if (watch != null) {
                if (cached == null) watch.root = root;
                install(query, watch, dirty);
                if (cached == null) root = null;
            }
            return data;
        } finally {
            if (root != null) root.release();
        }
    }

    private static DataObject current(PublishedFields preferred, Watch watch) {
        if (preferred == null) return null;
        return preferred.current(watch == null ? null : watch.cacheMark());
    }

    /** 成功前的通知只暂存在弱连接中。交付时只激活最终选中的来源及优先缓存。 */
    private final class Watch {
        final WeakReference<DirtyMarkTransfer> target;
        final BooleanSupplier valid;
        final PublishedFields preferred;
        final DirtyMarkTransfer.Link fileMark;
        DirtyMarkTransfer.Link cacheMark;
        volatile boolean retired;
        volatile boolean cacheChanged;
        volatile Root root;

        Watch(DirtyMarkTransfer dirty, BooleanSupplier valid, PublishedFields preferred) {
            this.target = new WeakReference<>(dirty);
            this.valid = valid;
            this.preferred = preferred;
            fileMark = new DirtyMarkTransfer.Link(dirty, () -> live() && root != null
                    && (preferred == null || preferred.current(null) == null));
        }

        boolean live() { return !closed && !retired && target.get() != null && valid.getAsBoolean(); }

        DirtyMarkTransfer cacheMark() {
            // 复核时用新连接覆盖首次探测。复核前已经发生且包含在本次快照中的变化无需再通知。
            cacheMark = new DirtyMarkTransfer.Link(target.get(), () -> {
                cacheChanged = true;
                return live();
            });
            return cacheMark.source();
        }
    }

    private void install(Query query, Watch next, DirtyMarkTransfer dirty) {
        Root previous = null;
        synchronized (watches) {
            check(next.valid);
            var group = watches.computeIfAbsent(query, ignored -> new ArrayList<>());
            var iterator = group.iterator();
            while (iterator.hasNext()) {
                var old = iterator.next();
                if (old.target.get() != dirty) continue;
                old.retired = true;
                previous = old.root;
                iterator.remove();
                break;
            }
            group.add(next);
        }
        if (previous != null) previous.release();
        if (next.cacheMark != null) next.cacheMark.activate();
        if (next.root != null) next.fileMark.activate();
    }

    /** 只在缓存有发布变化时复核其优先级。释放文件根不持有订阅表的锁。 */
    public void tick() {
        var releases = new ArrayList<Root>();
        synchronized (watches) {
            watches.values().removeIf(group -> {
                group.removeIf(watch -> {
                    boolean dead = !watch.live();
                    boolean changed = watch.cacheChanged;
                    if (changed) watch.cacheChanged = false;
                    if (watch.root != null && (dead || changed && watch.preferred.current(null) != null)) {
                        releases.add(watch.root);
                        watch.root = null;
                    }
                    if (dead) watch.retired = true;
                    return dead;
                });
                return group.isEmpty();
            });
        }
        releases.forEach(Root::release);
    }

    @Override public void close() {
        closed = true;
        tick();
    }
}

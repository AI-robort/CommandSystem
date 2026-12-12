package org.blackhuhu.commandsystem.subsystem.database.control_pack;

import net.minecraft.server.packs.resources.ResourceProvider;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheRegistry;
import org.blackhuhu.commandsystem.api.database.control_pack.render.ControlPackRenderBaker.Asset;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.PackSelection;
import org.blackhuhu.commandsystem.util.Side;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/** 每个逻辑端持有自己的队列、烘焙结果和监听。离开账号只撤下该账号的观察关系。 */
public final class ControlPackRuntime implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(ControlPackRuntime.class);
    private record Query(String pack, String key, Object binding) {}

    private final ControlPackRegistryImpl registry;
    private final PackBakes bakes;
    private final RenderProducts renders;
    private final Map<Query, WeakHashMap<DirtyMarkTransfer, PackSelection>> watchers = new HashMap<>();
    private CompletableFuture<Void> refresh;
    private int ticks;
    private volatile boolean closed;

    public ControlPackRuntime(Path root, Supplier<? extends ResourceProvider> resources,
                              ControlPackRegistryImpl registry, DataObjectCodec objects) {
        this(root, resources, registry, objects, null);
        if (!registry.renderBakers().isEmpty()) refresh();
    }

    /** 装配期仅登记私有存储。数据库冻结缓存注册表后统一调用 refresh。 */
    public ControlPackRuntime(Path root, Supplier<? extends ResourceProvider> resources,
                              ControlPackRegistryImpl registry, DataObjectCodec objects, ResourceCacheRegistry cache) {
        this.registry = registry;
        bakes = new PackBakes(root, resources, registry, objects, this::changed, cache);
        renders = new RenderProducts(registry, bakes);
    }

    public ControlPackRegistryImpl registry() { return registry; }

    /** 外观接收与存储复用本运行时的后台工作线程。 */
    public <T> CompletableFuture<T> submit(Callable<T> work) { return bakes.submit(work); }

    /** 仅供同端文件网准备任务在控制包队列中解析。选包变化时不得交付旧路径。 */
    public String file(PackSelection selection, String relativePath) throws IOException {
        selection.check();
        String path = bakes.file(selection.key(), relativePath);
        selection.check();
        return path;
    }

    CompletableFuture<DataObject> read(PackSelection selection, String key, DirtyMarkTransfer dirty) {
        selection.check();
        if (!registry.methods().containsKey(key)) throw new IllegalArgumentException("未知控制包内容 " + key);
        var query = new Query(selection.key(), key, selection.identity());
        return bakes.read(query.pack, key).thenApply(value -> {
            synchronized (watchers) {
                if (closed || !bakes.current(query.pack, key, value)) throw new IllegalStateException("控制包数据已过期");
                if (!selection.watch(dirty)) throw new SecurityException("控制包选择已失效");
                if (dirty != null) watchers.computeIfAbsent(query, ignored -> new WeakHashMap<>()).put(dirty, selection);
            }
            return value;
        });
    }

    private void changed(String pack, String key) {
        synchronized (watchers) {
            watchers.forEach((query, group) -> {
                if (!pack.equals(query.pack) || !key.equals(query.key)) return;
                group.forEach((dirty, selection) -> {
                    if (selection.valid()) dirty.markDirty();
                });
            });
        }
    }

    /** 只在确认订单时使用调用方已验证的选择。后续换包不改变订单持有的成品。 */
    public CompletableFuture<RenderProducts.Product> pin(PackSelection selection, String type, String entry) {
        selection.check();
        if (closed || registry.side() != Side.SERVER) throw new IllegalStateException("服务端控制包未就绪");
        return renders.pin(selection.key(), type, entry);
    }

    public boolean supports(Asset asset) {
        return !closed && registry.renderReaders().containsKey(asset.format());
    }

    /** 字节来自完整的分块重组，解码只在本端工作线程进行。 */
    public CompletableFuture<?> load(Asset asset, byte[] bytes) {
        if (!supports(asset) || bytes.length != asset.sizeBytes() || bytes.length > RenderProducts.MAX_BYTES) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("未知外观格式或长度错误"));
        }
        return bakes.submit(() -> {
            if (!RenderProducts.digest(bytes).equals(asset.sha256())) throw new IOException("外观摘要不匹配");
            try (var stream = new ByteArrayInputStream(bytes)) {
                var value = registry.renderReader(asset.format()).load(asset, stream);
                if (value == null || stream.available() != 0) throw new IOException("外观内容不完整或有尾随数据");
                return value;
            }
        });
    }

    /** 文件探测和热重载共用工作队列，慢盘时不堆积定时任务。 */
    public synchronized void tick() {
        if (closed || ++ticks < 20) return;
        ticks = 0;
        if (refresh == null || refresh.isDone()) refresh();
    }

    public synchronized CompletableFuture<Void> refresh() {
        if (closed) return CompletableFuture.failedFuture(new IllegalStateException("控制包已关闭"));
        refresh = bakes.refresh();
        if (!registry.renderBakers().isEmpty()) {
            var renderPass = bakes.submit(() -> {
                renders.refresh();
                return null;
            });
            refresh = CompletableFuture.allOf(refresh, renderPass);
        }
        refresh.whenComplete((ignored, error) -> {
            if (!closed && error != null) LOGGER.warn("控制包重载失败", error);
        });
        synchronized (watchers) {
            watchers.values().removeIf(group -> {
                group.values().removeIf(selection -> !selection.valid());
                return group.isEmpty();
            });
        }
        return refresh;
    }

    @Override public void close() {
        closed = true;
        synchronized (watchers) { watchers.clear(); }
        bakes.close();
    }
}

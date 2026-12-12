package org.blackhuhu.commandsystem.subsystem.database.construction;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCache.Artifact;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheRegistry;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheRegistry.StoreInfo;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheStore;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheType.Definition;
import org.blackhuhu.commandsystem.api.database.construction.ConstructionView.Shell;
import org.blackhuhu.commandsystem.api.database.construction.ConstructionView.Site;
import org.blackhuhu.commandsystem.api.database.control_pack.render.ControlPackRenderBaker.Asset;
import org.blackhuhu.commandsystem.api.database.control_pack.render.ControlPackRenderBaker.Format;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.Tag;
import org.blackhuhu.commandsystem.subsystem.database.DirtyListeners;
import org.blackhuhu.commandsystem.subsystem.database.control_pack.ControlPackRuntime;
import org.blackhuhu.commandsystem.util.Side;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.blackhuhu.commandsystem.subsystem.database.construction.ConstructionProtocol.*;

/** 消息和发布由客户端主线程串行处理。后台结果仅在仍有对应授权的 tick 进入视图。 */
public final class ConstructionClient {
    private static final Logger LOGGER = LoggerFactory.getLogger(ConstructionClient.class);
    private static final int MAX_PENDING = 8;
    private final DataObjectCodec codec;
    private final ControlPackRuntime packs;
    private final Supplier<Tag> binding;
    private final Consumer<DataObject> send;
    private final Map<UUID, Snapshot> sites = new LinkedHashMap<>();
    private final Map<Asset, Request> pending = new HashMap<>();
    private final Map<Format, ResourceCacheStore> stores = new HashMap<>();
    private final Map<Asset, Shell> cache = new LinkedHashMap<>(16, 0.75f, true);
    private final DirtyListeners listeners = new DirtyListeners();
    private Tag tag;
    private ResourceKey<Level> dimension;
    private long revision;
    private long tick;
    private boolean modified;
    private List<Site> published = List.of();

    private static final class Request {
        final Snapshot site;
        final long start;
        boolean failed;
        boolean requested;
        volatile boolean live = true;
        CompletableFuture<?> load;

        Request(Snapshot site, long start) {
            this.site = site;
            this.start = start;
        }
    }

    public ConstructionClient(DataObjectCodec codec, ControlPackRuntime packs, ResourceCacheRegistry registry, Supplier<Tag> binding,
                              Consumer<DataObject> send) {
        this.codec = codec;
        this.packs = packs;
        this.binding = binding;
        this.send = send;
        packs.registry().renderReaders().forEach((format, info) -> stores.put(format, registry.registerStore(
                new StoreInfo(definition(format), Side.SERVER, Side.CLIENT, info.provider(), info.implementationVersion()))));
    }

    private static Definition definition(Format format) {
        return new Definition(format.type(), format.version());
    }

    /** 没有建造方的控制包也可以按服务端已授权的完整成品引用复用本端磁盘。 */
    private CompletableFuture<?> restore(Asset asset) {
        var ref = new Artifact(definition(asset.format()), asset.sha256(), asset.sizeBytes());
        return packs.submit(() -> {
            try (var stream = stores.get(asset.format()).open(ref).orElse(null)) {
                return stream == null ? null : stream.readAllBytes();
            }
        }).thenCompose(bytes -> bytes == null ? CompletableFuture.completedFuture(null) : packs.load(asset, bytes));
    }

    private CompletableFuture<?> receiveAsset(Asset asset, byte[] bytes, Request request) {
        var expected = tag;
        return packs.load(asset, bytes).thenCompose(value -> packs.submit(() -> {
            if (!(value instanceof Shell shell) || !asset.equals(shell.asset())) throw new IOException("建筑外观引用不匹配");
            if (request.live && binding.get() == expected) {
                try {
                    stores.get(asset.format()).write(asset.sha256(), codec.builder().build(), out -> {
                        out.write(bytes);
                        if (!request.live || binding.get() != expected) throw new IOException("工地授权已失效");
                    });
                } catch (IOException failure) {
                    if (request.live) LOGGER.warn("外观缓存写入失败，本次仍使用已校验的数据", failure);
                }
            }
            return shell;
        }));
    }

    synchronized List<Site> visible(DirtyMarkTransfer dirty) {
        listeners.add(dirty);
        return binding.get() == tag ? published : List.of();
    }

    public synchronized void reset() {
        tag = null;
        dimension = null;
        revision = 0;
        sites.clear();
        pending.values().forEach(request -> request.live = false);
        pending.clear();
        cache.clear();
        publish();
    }

    private void checkBinding() {
        var current = binding.get();
        if (tag == current) return;
        reset();
        tag = current;
    }

    public synchronized void receive(DataObject packet) {
        checkBinding();
        if (tag == null) return;
        try {
            if (!tag.equals(Tag.from(packet))) return;
            UUID id = packet.get("job", UUID.class);
            long version = packet.getLong("revision");
            String op = packet.getString("op");
            if (CONTENT.equals(op)) {
                Snapshot site = sites.get(id);
                if (site == null || site.revision() != version || site.asset().isEmpty()) return;
                Asset asset = site.asset().get();
                Request request = pending.get(asset);
                if (request != null && request.requested && !request.failed && request.site == site && request.load == null) {
                    request.load = receiveAsset(asset, packet.get("bytes", byte[].class), request);
                }
                return;
            }
            // 数据库通道按发送顺序交付增删，补传可晚于其他工地的更新。
            if (version <= revision) return;
            if (SITE.equals(op)) {
                var site = site(packet, id, version);
                Shell ready = site.asset().map(cache::get).orElse(null);
                sites.put(id, ready == null ? site : site.with(ready));
            } else if (REMOVE.equals(op)) {
                sites.remove(id);
            } else return;
            pending.values().forEach(request -> {
                if (request.site.jobId().equals(id)) request.live = false;
            });
            revision = version;
            modified = true;
        } catch (RuntimeException failure) {
            LOGGER.warn("忽略无效的工地数据", failure);
        }
    }

    public synchronized void tick(ResourceKey<Level> world) {
        checkBinding();
        tick++;
        boolean changed = modified || dimension != world;
        dimension = world;
        var iterator = pending.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            var request = entry.getValue();
            if (sites.get(request.site.jobId()) != request.site || request.site.dimension() != world) {
                request.live = false;
                iterator.remove();
                continue;
            }
            if (request.failed) continue;
            if (request.load == null || !request.load.isDone()) {
                if (tick - request.start > 600) {
                    request.live = false;
                    iterator.remove();
                }
                continue;
            }
            Asset asset = entry.getKey();
            Object result = null;
            try {
                result = request.load.join();
            } catch (CompletionException failure) {
                if (request.requested) LOGGER.warn("建筑外观装载失败，保留占地", failure.getCause());
                else LOGGER.debug("建筑外观磁盘读取失败，尝试补传", failure.getCause());
            }
            if (result instanceof Shell shell && asset.equals(shell.asset())) {
                cache.put(asset, shell);
                if (cache.size() > 16) cache.remove(cache.keySet().iterator().next());
                sites.replaceAll((id, site) -> site.asset().filter(asset::equals).isPresent() ? site.with(shell) : site);
                changed = true;
                iterator.remove();
            } else if (!request.requested) {
                request.requested = true;
                request.load = null;
                send.accept(message(codec, tag, REQUEST, request.site.jobId(), request.site.revision()).build());
            } else {
                // 对同一授权不反复请求损坏的成品。撤销或更换引用时清除失败记录。
                request.load = null;
                request.failed = true;
            }
        }
        if (changed) publish();
        if (tag == null || world == null) return;
        long active = pending.values().stream().filter(request -> !request.failed).count();
        for (var site : sites.values()) {
            if (site.dimension() != world || site.shell().isPresent() || site.asset().isEmpty()) continue;
            Asset asset = site.asset().get();
            if (!packs.supports(asset) || pending.containsKey(asset)) continue;
            if (active++ >= MAX_PENDING) break;
            var request = new Request(site, tick);
            pending.put(asset, request);
            request.load = restore(asset);
        }
    }

    private void publish() {
        modified = false;
        var next = sites.values().stream().filter(site -> site.dimension() == dimension).<Site>map(site -> site).toList();
        if (!next.equals(published)) {
            published = next;
            listeners.markDirty();
        }
    }
}

package org.blackhuhu.commandsystem.subsystem.database.control_pack;

import org.blackhuhu.commandsystem.api.database.control_pack.render.ControlPackRenderBaker.Asset;
import org.blackhuhu.commandsystem.api.database.control_pack.render.ControlPackRenderBaker.Format;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/** 只有烘焙线程写索引。已确认的订单直接持有成品，替换索引不改变旧订单。 */
public final class RenderProducts {
    public static final int MAX_BYTES = 4 << 20;
    private static final Logger LOGGER = LoggerFactory.getLogger(RenderProducts.class);
    private record Group(String pack, Format format) {}
    private record Key(Group group, String entry) {}
    private record Inventory(PackBakes.Result<List<String>> list, Map<String, PackBakes.Result<Product>> items) {}
    private final ControlPackRegistryImpl registry;
    private final PackBakes bakes;
    private final Set<Key> failures = new HashSet<>();
    private volatile Map<Group, Inventory> published = Map.of();

    RenderProducts(ControlPackRegistryImpl registry, PackBakes bakes) {
        this.registry = registry;
        this.bakes = bakes;
    }

    public static final class Product {
        private final Asset asset;
        private final byte[] bytes;

        Product(Format format, byte[] bytes) {
            this.asset = new Asset(format, digest(bytes), bytes.length);
            this.bytes = bytes;
        }

        public Asset asset() { return asset; }
        public byte[] bytes() { return bytes.clone(); }
    }

    static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    CompletableFuture<Product> pin(String pack, String type, String entry) {
        var info = registry.renderBakers().get(type);
        if (info == null) return CompletableFuture.failedFuture(new IllegalArgumentException("未登记外观 " + type));
        var key = new Key(new Group(pack, info.format()), entry);
        Product ready = find(key);
        if (ready != null) return CompletableFuture.completedFuture(ready);
        // 首次烘焙尚未完成时只排队查找，不能在换包后重新解释请求。
        return bakes.submit(() -> {
            Product value = find(key);
            if (value == null) throw new IOException("未找到已烘焙外观 " + key);
            return value;
        });
    }

    private Product find(Key key) {
        var inventory = published.get(key.group);
        var item = inventory == null ? null : inventory.items.get(key.entry);
        return item == null ? null : item.value();
    }

    void refresh() throws IOException {
        var next = new HashMap<Group, Inventory>();
        var failed = new HashSet<Key>();
        for (String pack : bakes.packs()) {
            for (var info : registry.renderBakers().values()) {
                var group = new Group(pack, info.format());
                var old = published.get(group);
                try {
                    next.put(group, refresh(group, old, failed));
                } catch (IOException | RuntimeException failure) {
                    try {
                        if (old != null && bakes.sameSource(old.list)) next.put(group, old);
                    } catch (IOException unavailable) {
                        failure.addSuppressed(unavailable);
                    }
                    warn(failed, new Key(group, null), failure);
                }
            }
        }
        failures.retainAll(failed);
        published = Map.copyOf(next);
    }

    private void warn(Set<Key> failed, Key key, Exception failure) {
        failed.add(key);
        if (failures.add(key)) LOGGER.warn("控制包外观更新失败 {}", key, failure);
    }

    private Inventory refresh(Group group, Inventory previous, Set<Key> failed) throws IOException {
        var list = previous == null ? null : previous.list;
        var inputs = new ArrayList<PackBakes.Result<?>>();
        if (previous != null) {
            inputs.add(list);
            inputs.addAll(previous.items.values());
        }
        // 同一来源的清单和所有条目共用一次 ZIP 打开与文件核对。
        var valid = inputs.isEmpty() ? Set.of() : bakes.validTogether(group.pack, inputs);
        if (list != null && valid.size() == inputs.size() && list.value().size() == previous.items.size()) return previous;
        if (list == null || !valid.contains(list)) {
            list = bakes.build(group.pack, bakes.cache.listing(group.format), input -> {
                var names = new LinkedHashSet<String>();
                for (String entry : registry.renderBaker(group.format.type()).entries(input)) {
                    if (entry == null || entry.isBlank() || !names.add(entry)) throw new IOException("无效或重复的外观键");
                }
                return List.copyOf(names);
            });
        }
        var next = new HashMap<String, PackBakes.Result<Product>>();
        inputs.clear();
        inputs.add(list);
        for (String name : list.value()) {
            var old = previous == null ? null : previous.items.get(name);
            try {
                var candidate = old != null && valid.contains(old) ? old
                        : bakes.build(group.pack, bakes.cache.product(group.format, name), input -> {
                    var output = new BoundedOutput();
                    registry.renderBaker(group.format.type()).bake(name, input, output);
                    return new Product(group.format, output.bytes.toByteArray());
                });
                inputs.add(candidate);
                next.put(name, candidate);
            } catch (IOException | RuntimeException failure) {
                if (old != null && old.source().equals(list.source())) next.put(name, old);
                warn(failed, new Key(group, name), failure);
            }
        }
        if (bakes.validTogether(group.pack, inputs).size() != inputs.size()) throw new IOException("烘焙期间外观输入发生变化");
        return new Inventory(list, Map.copyOf(next));
    }

    private static final class BoundedOutput extends OutputStream {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        @Override public void write(int value) throws IOException {
            if (bytes.size() >= MAX_BYTES) throw new IOException("外观数据超限");
            bytes.write(value);
        }

        @Override public void write(byte[] data, int offset, int count) throws IOException {
            if (count > MAX_BYTES - bytes.size()) throw new IOException("外观数据超限");
            bytes.write(data, offset, count);
        }
    }
}

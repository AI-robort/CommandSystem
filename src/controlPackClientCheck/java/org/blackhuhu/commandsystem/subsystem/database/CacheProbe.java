package org.blackhuhu.commandsystem.subsystem.database;

import org.blackhuhu.commandsystem.api.database.cache.RegisterResourceCaches;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCache;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheRegistry;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheType;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.register_list.AutoRegistryHandler;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/** 仅随测试启动。验证完全不属于控制包的文件也能登记、烘焙、跨端发布和从磁盘恢复。 */
@Version("1.0")
@RegisterResourceCaches(key = "probe.cache")
public final class CacheProbe implements ResourceCacheType {
    private static final Definition FORMAT = new Definition("probe.file", 1);
    static final ResourceCache.Key KEY = new ResourceCache.Key(FORMAT.type(), "demo");
    static final AtomicInteger BAKES = new AtomicInteger();

    @RegisterResourceCaches.From(Side.SERVER)
    public static void from(ResourceCacheRegistry.Sender sender) {
        sender.registerSender(Pattern.compile("test-cache-source[.]txt"), new CacheProbe());
    }

    @RegisterResourceCaches.To(Side.CLIENT)
    public static void to(ResourceCacheRegistry.Receiver receiver) {
        receiver.registerReceiver(FORMAT, String.class, (key, in) -> new Loaded<>(
                new String(in.readAllBytes(), StandardCharsets.UTF_8),
                AutoRegistryHandler.createDataObjects().builder().put("label", "published").build()));
    }

    @Override public Definition definition() { return FORMAT; }
    @Override public Entry submit(String path, SourceFiles files) { return new Entry(KEY.id(), path, Set.of(), Set.of()); }
    @Override public void bake(Entry entry, Inputs inputs, OutputStream out) throws IOException {
        BAKES.incrementAndGet();
        try (var stream = inputs.openFile(entry.entryFile())) { stream.transferTo(out); }
    }
}

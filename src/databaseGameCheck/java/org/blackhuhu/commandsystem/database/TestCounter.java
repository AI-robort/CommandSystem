package org.blackhuhu.commandsystem.database;

import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.handle.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.database.registry.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

/** 客户端和独立测试服务端共用的存储。每张表各自计数。 */
@Version("1.0") @RegisterDatabase("test:counter")
public final class TestCounter implements DataStorage {
    static final AtomicInteger warmups = new AtomicInteger();
    static final CompletableFuture<DataObject> slow = new CompletableFuture<>();
    private long count;

    @RegisterDataHandle("test:counter")
    public static DataHandle handle(DataTable table, String key, DataObject request) {
        var storage = table.bridges(key, TestCounter.class);
        return table.handle(Map.of(
                "read", storage.wrap((s, args) -> CompletableFuture.completedFuture(value(s.count)), () -> true),
                "add", storage.write((s, args) -> CompletableFuture.completedFuture(() -> value(++s.count)),
                        () -> true, args -> true)));
    }

    @Bake @RegisterDataHandle(value = "test:warmup", side = Side.CLIENT)
    public static DataHandle warmup(DataTable table, String key, DataObject request) {
        var storage = table.bridges("test:counter", TestCounter.class);
        return table.handle(Map.of("slow", storage.wrap((s, args) -> {
            warmups.incrementAndGet();
            return slow;
        }, () -> true)));
    }

    @Override public void init(DataObject data) {}
    @Override public void saveOnRelease() {}
    @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
    @Override public boolean release(String key) { return false; }

    static DataObject value(long number) {
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("number", number));
    }
}

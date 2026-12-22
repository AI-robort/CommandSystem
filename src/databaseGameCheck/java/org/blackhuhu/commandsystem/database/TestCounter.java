package org.blackhuhu.commandsystem.database;

import org.blackhuhu.commandsystem.api.database.registry.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.storage.StorageContext;
import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/** 客户端和独立测试服务端共用的存储。每张表各自计数。 */
@Version("1.0") @RegisterDatabase("test:counter")
public class TestCounter implements DataStorage {
    static final AtomicInteger warmups = new AtomicInteger();
    static final AtomicInteger serverWarmups = new AtomicInteger();
    static final CompletableFuture<DataObject> slow = new CompletableFuture<>();
    private long count;
    DataNode node;

    CompletionStage<DataObject> read(DataObject args) {
        return CompletableFuture.completedFuture(value(count));
    }

    CompletionStage<Supplier<DataObject>> add(DataObject args) {
        return CompletableFuture.completedFuture(() -> change(count + 1));
    }

    CompletionStage<DataObject> warmup(DataObject args) {
        warmups.incrementAndGet();
        return slow;
    }

    CompletionStage<DataObject> serverWarmup(DataObject args) {
        serverWarmups.incrementAndGet();
        return CompletableFuture.completedFuture(value(7));
    }

    @Override public void init(StorageContext context) {
        node = context.node();
        context.load();
    }
    @Override public void load(Reader input) {
        if (input.hasWorld()) input.world().ifPresent(this::restore);
    }
    DataObject change(long next) {
        var data = value(next);
        node.put(data);
        count = next;
        return data;
    }
    void restore(DataObject data) { count = data.get("number").orElseThrow().toJava(Long.class); }
    @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
    @Override public boolean release(String key) { return false; }

    static DataObject value(long number) {
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("number", number));
    }

    /** 同样的计数操作，另一个注册类只用配置文件。 */
    @Version("1.0") @RegisterDatabase("test:config")
    public static final class Config extends TestCounter {
        @Override public void load(Reader input) {
            input.config("counters/value.json").ifPresent(this::restore);
        }

        @Override DataObject change(long next) {
            var data = value(next);
            node.putConfig("counters/value.json", data);
            restore(data);
            return data;
        }
    }
}

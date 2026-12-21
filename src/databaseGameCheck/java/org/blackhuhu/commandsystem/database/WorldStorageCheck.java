package org.blackhuhu.commandsystem.database;

import com.google.gson.JsonParser;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.TickTask;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity.SystemIdentity;
import org.blackhuhu.commandsystem.database.server.AccountSavedData;
import org.blackhuhu.commandsystem.util.data_object.codec.SnapshotCodec;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** 最后一次提交依赖主线程队列，只有在关服期间继续处理任务才能完成。 */
@EventBusSubscriber(modid = Commandsystem.MODID)
public final class WorldStorageCheck {
    private static final String KEY = "test:closing";
    private static CompletableFuture<DataObject> pending;
    private static CompletableFuture<DataObject> pendingConfig;

    /** 退出游戏后由独立 JVM 读取世界文件，确认系统表和玩家表都已经真正写盘。 */
    public static void main(String[] args) throws IOException {
        boolean integrated = "client".equals(args[1]);
        var file = Path.of(args[0], integrated ? "saves/DatabaseCheck" : "world",
                "data", AccountSavedData.NAME + ".dat");
        var tag = NbtIo.readCompressed(file, NbtAccounter.create(16 << 20));
        var saved = AccountSavedData.load(tag.getCompound("data"));
        var state = saved.snapshot();
        if (state.players().size() != 1) throw new AssertionError("测试世界玩家绑定有误");
        long player = value(saved, state.players().values().iterator().next(), "test:counter");
        long system = value(saved, state.system(), KEY);
        if (player != 1 || system != (integrated ? 2 : 1)) throw new AssertionError("账号存档内容不符");
        System.out.println("WorldStorageCheck passed " + file + " player=" + player + " system=" + system);
        if (saved.modules(state.system()).containsKey(List.of("test:config")))
            throw new AssertionError("配置专用模块也出现在世界存档中");
        Path config = Path.of(args[0], "config/command_system/storage");
        checkConfig(config.resolve("server").resolve(state.system().toString()), system);
        if (integrated) checkConfig(config.resolve("client/player"), 2);
    }

    private static void checkConfig(Path directory, long expected) throws IOException {
        Path file = directory.resolve("counters/value.json");
        long number = JsonParser.parseString(Files.readString(file)).getAsJsonObject().get("number").getAsLong();
        if (number != expected) throw new AssertionError("配置内容不符 " + file + " number=" + number);
        System.out.println("ConfigStorageCheck passed " + file + " number=" + number);
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    private static void write(ServerStoppingEvent event) {
        var server = event.getServer();
        var db = ServerAccountManager.getInstance();
        db.registerFactory(KEY, TestCounter::new);
        db.registerHandle(KEY, (table, key, request) -> {
            var target = table.bridges(KEY, TestCounter.class);
            return table.handle(Map.of("last", target.write((counter, input) -> {
                var task = new CompletableFuture<Supplier<DataObject>>();
                server.tell(new TickTask(server.getTickCount(), () -> counter.add(input).thenAccept(task::complete)));
                return task.orTimeout(10, TimeUnit.SECONDS);
            }, () -> true, ignored -> true)));
        });
        pending = db.call(new SystemIdentity() {}, KEY, null).get("last", null).toCompletableFuture();
        pendingConfig = db.call(new SystemIdentity() {}, "test:config", null).get("add", null).toCompletableFuture();
        if (pending.isDone()) throw new AssertionError("写请求必须在关服期间由主线程完成");
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    private static void verify(ServerStoppingEvent event) throws IOException {
        if (!pending.isDone()) throw new AssertionError("关服没有等待写入完成");
        var storage = event.getServer().overworld().getDataStorage();
        var saved = storage.computeIfAbsent(AccountSavedData.FACTORY, AccountSavedData.NAME);
        long count = value(saved, saved.snapshot().system(), KEY);
        if (pending.join().get("number").orElseThrow().toJava(Long.class) != count)
            throw new AssertionError("关服回执与存档内容不一致");
        if (!pendingConfig.isDone() || pendingConfig.join().get("number").orElseThrow().toJava(Long.class) != count)
            throw new AssertionError("配置未恢复或关服没有等待配置写入");
        Files.writeString(Path.of("storage-result.txt"), count + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    static long value(AccountSavedData saved, java.util.UUID id, String key) {
        var snapshot = saved.modules(id).get(List.of(key));
        if (snapshot == null) throw new AssertionError("缺少存档 " + key);
        return SnapshotCodec.decode(snapshot.bytes()).get("number").orElseThrow().toJava(Long.class);
    }
}

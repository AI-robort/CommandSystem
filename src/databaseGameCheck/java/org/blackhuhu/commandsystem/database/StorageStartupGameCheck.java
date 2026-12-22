package org.blackhuhu.commandsystem.database;

import net.minecraft.server.TickTask;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.server.ServerLifecycleHooks;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.database.registry.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.storage.StartupPlan;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.server.AccountSavedData;
import org.blackhuhu.commandsystem.api.database.storage.StorageContext;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs;
import org.blackhuhu.commandsystem.database.table.StorageSnapshot;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.data_object.codec.SnapshotCodec;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/** 测试专用。单人游戏真实存取两次，专用测试服务端预置一个完全没有绑定的账号。 */
@Version("1.0")
@RegisterDatabase(value = StorageStartupGameCheck.KEY, side = Side.SERVER)
@EventBusSubscriber(modid = Commandsystem.MODID)
public final class StorageStartupGameCheck extends TestCounter implements DataStorage.Parent {
    static final String KEY = "test:offline_start";
    private static final UUID OFFLINE = UUID.randomUUID();
    private static UUID started;
    private static int count;
    private DataTable owner;
    private boolean stopping;

    private static void request(StartupPlan plan, UUID account) {
        plan.require(account, KEY);
        plan.require(account, "test:counter");
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    private static void seedDedicated(ServerStartingEvent event) {
        if (System.getProperty("commandsystem.databaseServerCheck") == null) return;
        var saved = event.getServer().overworld().getDataStorage()
                .computeIfAbsent(AccountSavedData.FACTORY, AccountSavedData.NAME);
        saved.store(Set.of(OFFLINE), Map.of());
        // 用已有存档格式预置离线目标，不能提前实例化系统表或调用模块的保存方法。
        var targets = List.of(Map.of("account", OFFLINE, "path", List.of(KEY)),
                Map.of("account", OFFLINE, "path", List.of("test:counter")));
        var plan = BuiltinCodecs.fromMap(DataObjectTypeRegister.shared(), Map.of("targets", targets));
        saved.storeModules(saved.snapshot().system(), Map.of(List.of(StartupPlan.KEY),
                new StorageSnapshot(SnapshotCodec.encode(plan))));
        saved.storeModules(OFFLINE, Map.of(List.of("test:counter"), new StorageSnapshot(SnapshotCodec.encode(value(1)))));
    }

    @Override public void attach(DataTable table, Predicate<String> releaseChild) { owner = table; }

    @Override public void init(StorageContext context) {
        super.init(context);
        // 启动期的异步初始化也可能需要回到主线程。若服务端直接 join，会在此处超时。
        var server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) throw new AssertionError("服务器尚未就绪");
        CompletableFuture.runAsync(() -> {
            if (!server.isSameThread()) throw new AssertionError("初始化回调没有回到服务端线程");
        }, server).orTimeout(5, TimeUnit.SECONDS).join();
    }

    @Override public void start() {
        var server = ServerLifecycleHooks.getCurrentServer();
        if (server == null || !server.isSameThread() || server.getPlayerCount() != 0)
            throw new AssertionError("必须在玩家登录前的服务端线程启动");
        var counter = (TestCounter) owner.getInstance().stream().filter(s -> s.getClass() == TestCounter.class)
                .findFirst().orElseThrow(() -> new AssertionError("其他目标尚未初始化"));
        if (counter.read(null).toCompletableFuture().join().get("number").orElseThrow().toJava(Long.class) != 1L)
            throw new AssertionError("其他目标在 start 时还没有读回世界数据");
        started = owner.getAccount();
        count++;
        System.out.println("StorageStartupGameCheck start on server thread, online=0, restored peer=1");
    }

    /** 最后一帧交给服务端主线程，关服后由另一个 JVM 核对世界文件。 */
    @Override public CompletableFuture<Void> stop() {
        var server = ServerLifecycleHooks.getCurrentServer();
        if (stopping || server == null || server.isSameThread()) throw new AssertionError("停止次数或调度线程错误");
        stopping = true;
        var done = new CompletableFuture<Void>();
        server.tell(new TickTask(server.getTickCount(), () -> {
            if (!server.isSameThread()) throw new AssertionError("最终快照未在服务端线程提交");
            change(73);
            System.out.println("StorageStartupGameCheck final server frame 73");
            done.complete(null);
        }));
        return done.orTimeout(5, TimeUnit.SECONDS);
    }

    static void login(UUID account, int previousLogins) {
        if (previousLogins == 0) {
            if (count != 0) throw new AssertionError("空清单提前启动了任务");
            var system = ServerAccountManager.getInstance().getSystemAccount();
            var plan = system.getInstance().stream().filter(StartupPlan.class::isInstance)
                    .map(StartupPlan.class::cast).findFirst().orElseThrow();
            request(plan, account);
        } else if (count != 1 || !account.equals(started)) {
            throw new AssertionError("重进世界时未在登录前恢复原账号");
        }
    }

    static void verifyDedicated() {
        if (!OFFLINE.equals(started) || count != 1) throw new AssertionError("无玩家绑定的账号没有启动");
    }
}

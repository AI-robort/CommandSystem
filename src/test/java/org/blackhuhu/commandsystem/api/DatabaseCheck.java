package org.blackhuhu.commandsystem.api;

import net.minecraft.nbt.CompoundTag;
import net.neoforged.api.distmarker.Dist;
import org.blackhuhu.commandsystem.api.database.handle.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.database.registry.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.PermissionBridge;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.ClientFixture;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.database.ServerFixture;
import org.blackhuhu.commandsystem.database.cache.BakeFileReader;
import org.blackhuhu.commandsystem.database.cache.BakeFileWriter;
import org.blackhuhu.commandsystem.database.server.AccountSavedData;
import org.blackhuhu.commandsystem.database.server.StartupPlanStorage;
import org.blackhuhu.commandsystem.register_list.FileCodecRegister;
import org.blackhuhu.commandsystem.subsystem.DataBase.GestureHandle;
import org.blackhuhu.commandsystem.subsystem.DataBase.GestureStorage;
import org.blackhuhu.commandsystem.subsystem.control_pack.ControlPack;
import org.blackhuhu.commandsystem.subsystem.control_pack.ControlPackHandle;
import org.blackhuhu.commandsystem.subsystem.file_reader_write.JsonFileReader;
import org.blackhuhu.commandsystem.subsystem.file_reader_write.JsonFileWriter;
import org.blackhuhu.commandsystem.subsystem.file_save.defaults.Build;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.file_reader_write.DataFileReaderImpl;

import java.nio.file.Files;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/** 与正式环境共用 FML 扫描和选版。业务调用均从人工确定的接口进入。 */
public final class DatabaseCheck {
    private static final AtomicInteger created = new AtomicInteger();
    private static final AtomicInteger initialized = new AtomicInteger();
    private static final AtomicInteger reads = new AtomicInteger();
    private static final AtomicInteger commits = new AtomicInteger();
    private static final AtomicInteger stops = new AtomicInteger();
    private static volatile boolean allowed = true;
    private static volatile CompletableFuture<Supplier<DataObject>> pendingWrite;

    @Version("1.9") @RegisterDatabase("profiles")
    static class Old {} // 落选工厂不应被解析

    @RegisterDataHandle("obsolete")
    static class UnversionedHandle {
        static DataHandle getHandle(DataTable table, DataObject request) {
            return ProfileHandle.getHandle(table, "profile", request);
        }
    }

    @Version("2") @RegisterDataHandle("profile")
    static class ProfileHandle {
        static DataHandle getHandle(DataTable table, String key, DataObject request) {
            var profile = table.bridges("profiles", Profile.class);
            return table.handle(Map.of(
                    "read", profile.wrap(Profile::read, () -> allowed),
                    "write", profile.write(Profile::write, () -> allowed, data -> data != null),
                    "forbidden", profile.wrap(Profile::read, () -> false),
                    "child", profile.child("more", Profile.class).wrap(Profile::read, () -> allowed)));
        }
    }

    @Version("1") @RegisterDataHandle(value = "only_server", side = Side.SERVER)
    static class ServerHandle {
        static DataHandle getHandle(DataTable table, DataObject data) {
            return ProfileHandle.getHandle(table, "profile", data);
        }
    }

    @Version("1.10") @RegisterDatabase("profiles")
    static class Profile implements DataStorage {
        private String name;
        Profile() { created.incrementAndGet(); }

        @Override public void init(DataObject data) {
            name = data.get("name").map(field -> field.toJava(String.class)).orElse("new");
            initialized.incrementAndGet();
        }

        CompletionStage<DataObject> read(DataObject data) {
            reads.incrementAndGet();
            return CompletableFuture.completedFuture(object("name", name));
        }

        CompletionStage<Supplier<DataObject>> write(DataObject data) {
            var waiting = pendingWrite;
            if (waiting != null) return waiting;
            return CompletableFuture.completedFuture(() -> {
                name = text(data, "name");
                commits.incrementAndGet();
                return object("name", name);
            });
        }

        @Override public Supplier<? extends DataStorage> childFactory(String key) {
            return key.equals("more") ? Profile::new : null;
        }
        @Override public CompletionStage<Void> stop() {
            stops.incrementAndGet();
            return CompletableFuture.completedFuture(null);
        }
        @Override public void saveOnRelease() { throw new AssertionError("数据存储不应再收到保存回调"); }
        @Override public boolean release(String key) { return false; }
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
    }

    public static void main(String[] args) throws Exception {
        checkManagerApi(ClientManager.class, org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.ClientManager.class);
        checkManagerApi(ServerAccountManager.class,
                org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.ServerAccountManager.class);
        var rules = RegistryScan.rules();
        check(rules.containsKey(RegisterDatabase.class.getName()) && rules.containsKey(RegisterDataHandle.class.getName()),
                "工厂和句柄必须各自登记顶层选版规则");
        RegistryScan.scan(VersionRegistrationCheck.read(Old.class, ProfileHandle.class, Profile.class,
                UnversionedHandle.class, ServerHandle.class, GestureStorage.class, GestureHandle.class,
                Build.class, ControlPack.class, ControlPackHandle.class, StartupPlanStorage.class,
                BuildConfigCheck.Old.class, BuildConfigCheck.Extra.class, BuildConfigCheck.ReadOnly.class,
                DatabaseConfigCheck.Options.class, DatabaseConfigCheck.Handle.class, JsonFileReader.class, JsonFileWriter.class,
                BakeFileReader.class, BakeFileWriter.class, DatabaseBakeCheck.Baking.class,
                DatabaseBakeCheck.Catalog.class, DatabaseBakeCheck.Personal.class, DatabaseBakeCheck.RuntimeData.class,
                DatabaseBakeCheck.FileData.class, DatabaseNetworkCheck.Echo.class, DatabaseNetworkCheck.EchoHandle.class),
                Dist.CLIENT, "test", rules);
        DatabaseRegistrationCheck.scan(rules);
        FileRegistryCheck.scan(rules);
        RegistryScan.registerMembers(rules, Dist.CLIENT);
        var files = new DataFileReaderImpl();
        FileCodecRegister.install(files);
        var cache = Files.createTempDirectory("database-check-");
        var saved = new AccountSavedData();
        expectUnavailable(ClientManager::getInstance);
        expectUnavailable(ServerAccountManager::getInstance);
        ClientFixture.start(cache, files);
        try {
            var client = ClientManager.getInstance();
            expectUnavailable(ServerAccountManager::getInstance);
            ServerFixture.start(saved, cache, files, null);
            var server = ServerAccountManager.getInstance();
            expectUnavailable(() -> ClientFixture.start(cache, files));
            expectUnavailable(() -> ServerFixture.start(saved, cache, files, null));
            check(client.getRegistry() != server.getRegistry(), "两端必须独立");
            var readers = java.util.stream.IntStream.range(0, 32)
                    .mapToObj(i -> CompletableFuture.runAsync(() -> {
                        check(ClientManager.getInstance() == client, "客户端并发取到不同实例");
                        check(ServerAccountManager.getInstance() == server, "服务端并发取到不同实例");
                    })).toArray(CompletableFuture[]::new);
            await(CompletableFuture.allOf(readers));
            local(client);
            DatabaseRegistrationCheck.run();
            accounts(server, saved);
            check(ClientManager.getInstance() == client, "服务端重启不能更换客户端管理器");
        } finally {
            ServerFixture.stop();
            ClientFixture.stop();
        }
        expectUnavailable(ClientManager::getInstance);
        expectUnavailable(ServerAccountManager::getInstance);
        System.out.println("Database manager singleton lifecycle passed");
        check(stops.get() >= 3, "关闭应停止所有已创建的实例");
        check(java.util.Arrays.stream(DataStorage.class.getMethods()).noneMatch(m -> m.getName().equals("save")),
                "DataStorage 仍然提供保存回调");
        DatabaseStorageCheck.run(files);
        StorageContextCheck.run(files);
        DatabaseStartupCheck.run(files);
        DatabaseStopCheck.run(files);
        DatabaseStopTimeoutCheck.run(files);
        DatabaseConfigCheck.run(files);
        FileRegistryCheck.run(files);
        BuildConfigCheck.run(files);
        DatabaseBakeCheck.run(files);
        new DatabaseNetworkCheck().run(files, java.util.Arrays.asList(args).contains("timeout"));
        ControlPackCheck.run();
        System.out.println("DatabaseCheck passed");
    }

    private static void local(org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.ClientManager client) throws Exception {
        check(client.getPlayerAccount() != client.getSystemAccount(), "客户端系统账号独立");
        check(client.getPlayerAccount().has("profiles", DataStorage.class), "登记工厂元数据");
        check(rejected(client.call("obsolete", null)) && rejected(client.call("only_server", null)), "选版和端别");
        var table = client.getPlayerAccount();
        await(table.update("profiles", object("name", "old")));
        await(table.update("profiles", object("name", "first")));
        DataHandle first = ClientManager.getInstance().call("profile", null);
        DataHandle second = client.getRegistry().call("profile", null);
        check(first.key().orElseThrow().equals("200") && first.getBridges().size() == 3, "过滤被拒绝的操作");
        PermissionBridge read = first.getBridges().get("read");
        PermissionBridge mirror = second.getBridges().get("read");
        check(created.get() == 0 && table.getInstance().isEmpty() && read != mirror, "签发不触发构造");
        var preparations = java.util.stream.IntStream.range(0, 40)
                .mapToObj(i -> CompletableFuture.runAsync(() -> read.prepare().toCompletableFuture().join()))
                .toArray(CompletableFuture[]::new);
        await(CompletableFuture.allOf(preparations));
        check(created.get() == 1 && initialized.get() == 1 && reads.get() == 0, "并发预热仅初始化一次");
        check(text(await(first.get("read", null)), "name").equals("first"), "未加载时保留最新初值");
        check(text(await(first.get("write", object("name", "changed"))), "name").equals("changed"), "写入");
        check(read.getDirtyMark().getAsBoolean() && mirror.getDirtyMark().getAsBoolean(), "写入通知全部依赖桥");
        check(text(await(read.call(null)), "name").equals("changed"), "刷新后的值");
        check(!read.getDirtyMark().getAsBoolean() && mirror.getDirtyMark().getAsBoolean(), "脏标记独立置净");
        check(text(await(first.get("child", null)), "name").equals("new") && created.get() == 2
                && table.getInstance().size() == 2, "按层加载并列出已创建的各级实例");
        check(table.release("profiles") && table.getInstance().isEmpty(), "按树释放空闲实例");
        await(first.get("child", null));
        check(created.get() == 4 && table.getInstance().size() == 2, "原桥复用未绑定方法并逐级重建");
        check(code(await(first.get("unknown", null))).equals("NO_BRIDGE"), "未知操作");
        allowed = false;
        check(rejected(client.call("profile", null)) && code(await(read.call(null))).equals("REAPPLY"), "撤权");
        expectFailure(read.prepare());
        allowed = true;
        table.init(object(GestureStorage.KEY, object("Ctrl+F", "find")));
        var gesture = client.call(GestureStorage.KEY, null);
        check(text(await(gesture.get("resolve", object("keys", " f + ctrl "))), "gesture").equals("find"), "手势键");
        var tries = new AtomicInteger();
        client.registerFactory("retry", () -> new Profile() {
            @Override public void init(DataObject data) {
                if (tries.getAndIncrement() == 0) throw new IllegalStateException("首次失败");
            }
        });
        expectFailure(table.getDataStorage("retry"));
        check(await(table.getDataStorage("retry")) != null && tries.get() == 2, "加载失败重建");
        check(await(client.get("retry")) != await(client.getRegistry().get("retry")), "工厂每次创建新实例");
        client.registerHandle("invalid", (target, key, request) -> target.handle(Map.of(
                "type", target.bridges("profiles", GestureStorage.class).wrap(GestureStorage::resolve, () -> true),
                "missing", target.bridges("missing", Profile.class).wrap(Profile::read, () -> true))));
        var invalid = client.call("invalid", null).getBridges();
        expectFailure(invalid.get("type").prepare());
        expectFailure(invalid.get("missing").prepare());
        expectFailure(client.get("missing"));
        check(table.getInstance().size() == 4, "缺失工厂不得发布占位实例");
        client.registerHandle("profile", (target, name, request) -> target.handle(Map.of()));
        check(rejected(client.call("profile", null)), "手工同键后登记者覆盖");
    }

    private static void accounts(org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.ServerAccountManager server,
                                 AccountSavedData saved) throws Exception {
        var firstId = UUID.randomUUID();
        var secondId = UUID.randomUUID();
        CallIdentity.PlayerIdentity first = () -> firstId;
        CallIdentity.PlayerIdentity second = () -> secondId;
        check(rejected(server.call(first, "profile", null)) && rejected(server.call("profile", null))
                && rejected(server.call(null, "profile", null)), "未绑定与缺身份不得回退系统账号");
        try {
            server.getAccountUuid(first);
            throw new AssertionError("缺少账号应抛出异常");
        } catch (NoSuchElementException expected) {}
        check(server.createAccount(first) && server.createAccount(second) && !server.createAccount(first), "创建账号");
        var a = server.getAccountUuid(first);
        var b = server.getAccountUuid(second);
        var table = server.getDataTable(a);
        check(table != server.getDataTable(b) && table != server.getSystemAccount(), "账号隔离");
        var original = ServerAccountManager.getInstance().call(first, "only_server", null);
        var other = server.call(second, "profile", null);
        await(original.get("write", object("name", "private")));
        check(text(await(other.get("read", null)), "name").equals("new"), "私有内容隔离");
        var system = server.call(new CallIdentity.SystemIdentity() {}, "profile", null);
        check(text(await(system.get("read", null)), "name").equals("new"), "系统表独立");
        int before = commits.get();
        pendingWrite = new CompletableFuture<>();
        var pending = original.get("write", object("name", "unsafe"));
        var update = table.update("profiles", object("name", "refresh"));
        check(!update.toCompletableFuture().isDone() && !table.release("profiles"), "更新或释放等待在途调用");
        check(server.setAccount(first, b), "切号");
        pendingWrite.complete(() -> { commits.incrementAndGet(); return object("name", "unsafe"); });
        pendingWrite = null;
        check(code(await(pending)).equals("REAPPLY") && commits.get() == before, "切号后不得提交");
        await(update);
        check(server.setAccount(first, a) && server.getDataTable(a) == table, "切回保留表");
        check(code(await(original.get("read", null))).equals("REAPPLY"), "切回不能恢复旧授权");
        check(text(await(server.call(first, "profile", null).get("read", null)), "name").equals("refresh"), "顺序更新");
        check(!server.setAccount(first, UUID.randomUUID()), "拒绝不存在的账号");
        server.save();
        var nbt = saved.save(new CompoundTag(), null);
        check(!server.setAccount(first, nbt.getUUID("system")), "禁止玩家绑定系统账号");
        ServerFixture.stop();
        expectUnavailable(ServerAccountManager::getInstance);
        ServerFixture.start(AccountSavedData.load(nbt), Files.createTempDirectory("accounts-"),
                new DataFileReaderImpl(), null);
        var manager = ServerAccountManager.getInstance();
        check(manager != server && manager.getRegistry() != server.getRegistry(), "新服务端复用了已关闭的管理器");
        check(code(await(other.get("read", null))).equals("REAPPLY") && rejected(server.call(first, "profile", null)),
                "旧管理器和旧桥必须失效");
        manager.Load();
        check(manager.getAccountUuid(first).equals(a) && manager.getAccountUuid(second).equals(b), "存档恢复绑定");
        check(manager.getDataTable(nbt.getUUID("system")) == manager.getSystemAccount(), "恢复原系统账号");
        var old = manager.call(first, "profile", null);
        ServerFixture.disconnect(firstId);
        check(code(await(old.get("read", null))).equals("REAPPLY"), "离线撤销旧授权");
        ServerFixture.login(firstId);
        check(manager.getAccountUuid(first).equals(a) && ServerFixture.destroy(a), "重连与销毁");
        check(rejected(manager.call(first, "profile", null)), "销毁后不得使用原账号");
    }

    private static void checkManagerApi(Class<?> manager, Class<?> contract) throws ReflectiveOperationException {
        var getter = manager.getMethod("getInstance");
        check(contract.isInterface() && getter.getReturnType() == contract, "getInstance 必须声明返回原接口");
        check(manager.getConstructors().length == 0, "管理器不得公开构造器");
        for (var method : manager.getMethods()) {
            if (method.getDeclaringClass() == Object.class || method.equals(getter)) continue;
            var declaration = contract.getMethod(method.getName(), method.getParameterTypes());
            check(method.getReturnType() == declaration.getReturnType()
                    && !java.lang.reflect.Modifier.isStatic(method.getModifiers()), "管理器公开了接口外方法 " + method);
        }
    }

    static void awaitShutdownStart(Runnable current) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (true) {
            try { current.run(); }
            catch (IllegalStateException closed) { return; }
            if (System.nanoTime() > deadline) throw new AssertionError("未开始关闭");
            Thread.sleep(1);
        }
    }

    private static void expectUnavailable(Runnable action) {
        try {
            action.run();
            throw new AssertionError("未启动时取实例或重复启动应被拒绝");
        } catch (IllegalStateException expected) {}
    }

    static DataObject object(String key, Object value) {
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of(key, value));
    }

    static String text(DataObject data, String key) {
        return data.get(key).orElseThrow(() -> new AssertionError("缺少 " + key + " 字段 " + data.values().keySet()))
                .toJava(String.class);
    }

    static String code(DataObject data) { return text(data, "errorCode"); }
    static boolean rejected(DataHandle handle) {
        return handle.key().orElseThrow().equals(DataHandle.errorKey) && handle.getBridges().isEmpty();
    }

    static <T> T await(CompletionStage<T> stage) throws Exception {
        return stage.toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    static void expectFailure(CompletionStage<?> stage) throws Exception {
        try {
            await(stage);
            throw new AssertionError("应异常完成");
        } catch (java.util.concurrent.ExecutionException expected) {}
    }

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}

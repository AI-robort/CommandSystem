package org.blackhuhu.commandsystem.api;

import net.neoforged.api.distmarker.Dist;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.Bake;
import org.blackhuhu.commandsystem.api.database.annotation.RegisterDataBridge;
import org.blackhuhu.commandsystem.api.database.annotation.RegisterDefaultFile;
import org.blackhuhu.commandsystem.api.database.cache.BakeFunction;
import org.blackhuhu.commandsystem.api.database.cache.BakePort;
import org.blackhuhu.commandsystem.api.database.file.BuildReader;
import org.blackhuhu.commandsystem.api.database.registry.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.subsystem.file_save.ConfigWriter;
import org.blackhuhu.commandsystem.api.subsystem.file_save.RegisterFileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDatabase;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.util.Side;

import java.io.File;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** 使用 FML 扫描测试字节码。只测登记和实际方法分派，不启动烘焙线程或写文件。 */
public final class DatabaseRegistrationCheck {
    private static final AtomicInteger loaded = new AtomicInteger();
    private static final AtomicInteger created = new AtomicInteger();
    private static final AtomicInteger initialized = new AtomicInteger();
    private static final AtomicInteger released = new AtomicInteger();
    private static final Set<Store> receivers = ConcurrentHashMap.newKeySet();
    private static final DataTable first = token(DataTable.class);
    private static final DataTable second = token(DataTable.class);
    private static final DataObject request = new org.blackhuhu.commandsystem.util.data_object.DataObject();
    private static final DataHandle issued = token(DataHandle.class);
    private static final ConfigWriter writer = token(ConfigWriter.class);
    private static final AtomicReference<BakeFunction> queued = new AtomicReference<>();
    private static final BakePort port = queued::set;

    private static <T> T token(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (p, method, args) -> { throw new AssertionError("注册层不应自行调用 " + method); }));
    }

    static class Base implements DataStorage {
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
        @RegisterDefaultFile void inherited(ConfigWriter value) { throw new AssertionError("不登记继承方法"); }
    }

    @Version("1.9") @RegisterDatabase("store")
    static class Losing { @RegisterDefaultFile static int bad() { return -1; } }

    @Version("1.10") @RegisterDatabase("store")
    static final class Store extends Base implements BakeFunction {
        static { loaded.incrementAndGet(); }
        private FileRegistry files;
        private Store() { created.incrementAndGet(); }
        @Override public void init(DataObject data) {
            check(data.values().keySet().equals(Set.of(FILE_REGISTRY, CHILDREN, CHANGES, BUILD_READER)),
                    "共享初始化只接收四项公共依赖");
            check(data.get(BUILD_READER).orElseThrow().toJava(Object.class) instanceof BuildReader,
                    "共享初始化需要本端 BuildReader");
            files = data.get(FILE_REGISTRY).orElseThrow().toJava(FileRegistry.class);
            initialized.incrementAndGet();
        }
        @Override public void saveOnRelease() { released.incrementAndGet(); }

        @Override public void bake(BakePort value) {
            check(port == value && files != null, "烘焙端口或初始化错误");
            receivers.add(this);
            value.submit(p -> check(p == port, "生成函数收到其他端口"));
        }

        void other(BakePort value) { throw new AssertionError("不能调用未登记的方法"); }

        @Bake(value = "summary", product = "summary.json")
        private DataObject assembleSummary(BakePort port) { throw new AssertionError("注册时不应烘焙"); }

        @RegisterDefaultFile void build(ConfigWriter value) {
            check(writer == value && files != null, "默认文件写入头不符");
            receivers.add(this);
        }

        @RegisterDefaultFile private void another(ConfigWriter value) {
            throw new AssertionError("不应主动构建默认文件");
        }

        @RegisterDataBridge private CompletionStage<DataObject> read(DataTable table, DataObject input) {
            check(table == first && files != null, "普通桥收到其他账号或未初始化");
            receivers.add(this);
            return CompletableFuture.completedFuture(input);
        }

        @RegisterDataBridge("watch")
        private CompletableFuture<DataObject> read(DataTable table, DataObject input, DirtyMarkTransfer dirty) {
            check(table == second && input == request, "监听桥未收到本次账号和参数");
            receivers.add(this);
            dirty.markDirty();
            return CompletableFuture.completedFuture(input);
        }
    }

    @Version("6") @RegisterDataHandle("store")
    static class LosingHandle {} // 缺少签发方法。落选时不能参与解析。

    @Version("7") @RegisterDataHandle(value = "store", localOnly = true)
    static class Handle {
        private static DataHandle getHandle(DataTable table, String key, DataObject data) {
            check(table == first && key.equals("store") && data == request, "签发参数错误");
            return issued;
        }
    }

    @Version("8") @RegisterDataHandle(value = "store", side = Side.SERVER)
    static class ServerHandle {
        private static DataHandle getHandle(DataTable table, DataObject data) {
            check(table == second && data == request, "服务端句柄未取得本次参数");
            return issued;
        }
    }

    @Version("1") @RegisterDataHandle(value = "short", side = Side.SERVER)
    static class ShortHandle {
        static DataHandle getHandle(DataTable table, DataObject data) {
            check(table == second && data == null, "短签名参数错误");
            return issued;
        }
    }

    @Version("2") @RegisterDatabase(value = "selected", side = Side.CLIENT)
    static class ClientType extends Base {}

    @Version("1") @RegisterDatabase("selected")
    static class CommonType extends Base {}

    @RegisterDatabase("unversioned")
    static class Unversioned {}

    @Version("1") @RegisterDatabase("root_file/demo")
    static class Flat extends Base {}

    @Version("1") @RegisterFileModule("demo")
    static class Folder extends Base implements FileModule {
        @Override public Optional<File> resolve(String key) { return Optional.empty(); }
        @RegisterDefaultFile private void declare(ConfigWriter value) { check(value == writer, "文件模块写入头错误"); }
    }

    static class Retry extends Base {
        static int attempts;
        @Override public void init(DataObject data) {
            if (++attempts == 1) throw new IllegalStateException("expected first init failure");
        }
        @RegisterDataBridge CompletionStage<DataObject> retry(DataTable table, DataObject data) {
            return CompletableFuture.completedFuture(data);
        }
    }

    static class Waiting extends Base {
        static final AtomicInteger stops = new AtomicInteger();
        static final CompletableFuture<DataObject> result = new CompletableFuture<>();
        @RegisterDataBridge CompletionStage<DataObject> waitForReply(DataTable table, DataObject input) {
            return result;
        }
        @Override public void saveOnRelease() { stops.incrementAndGet(); }
    }

    static class NeverUsed extends Base {
        NeverUsed() { throw new AssertionError("关闭时构造了未使用的存储"); }
    }

    public static void main(String[] args) throws Exception {
        var rules = RegistryScan.rules();
        RegistryScan.scan(VersionRegistrationCheck.read(Losing.class, CommonType.class, Unversioned.class,
                Flat.class, Folder.class, LosingHandle.class), Dist.CLIENT, "base", rules);
        RegistryScan.scan(VersionRegistrationCheck.read(Store.class, Handle.class, ShortHandle.class,
                ClientType.class, ServerHandle.class), Dist.CLIENT, "addon", rules);
        RegistryScan.registerMembers(rules, Dist.CLIENT);
        check(ClientManager.class.getSuperclass() == ServerAccountManager.class.getSuperclass()
                        && java.lang.reflect.Modifier.isAbstract(ClientManager.class.getSuperclass().getModifiers()),
                "两个管理器未共用抽象基类");
        check(ClientManager.class.getMethod("getInstance").getReturnType() ==
                org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.ClientManager.class,
                "客户端未返回指定接口");
        check(ServerAccountManager.class.getMethod("getInstance").getReturnType() ==
                org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.ServerAccountManager.class,
                "服务端未返回指定接口");
        expectFailure(ClientManager::getInstance);
        expectFailure(ServerAccountManager::getInstance);
        ClientManager.Lifecycle.start();
        ServerAccountManager.Lifecycle.start();
        try {
            org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.ClientManager clientManager =
                    ClientManager.getInstance();
            org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.ServerAccountManager serverManager =
                    ServerAccountManager.getInstance();
            var client = clientManager.getRegistry();
            var server = serverManager.getRegistry();
            check(clientManager == ClientManager.getInstance() && serverManager == ServerAccountManager.getInstance()
                    && client == ClientManager.getInstance().getRegistry(), "管理器或注册表重复创建");
            check(client != server && server == ServerAccountManager.getInstance().getRegistry(), "注册表分端错误");
            expectFailure(ServerAccountManager.Lifecycle::start);
            expectFailure(ClientManager.Lifecycle::start);
            selection(client, server);
            var oldHandle = server.handles().get("store");
            var storage = server.storages().get(List.of("store"));
            concurrentUse(storage);
            check(((Store) storage.get()).files == server.fileRegistry(), "初始化用了其他端的文件表");
            var local = client.storages().get(List.of("store"));
            check(local.get() != storage.get() && ((Store) local.get()).files == client.fileRegistry()
                    && created.get() == 2 && initialized.get() == 2, "客户端存储未独立创建");
            check(serverManager.get("store").toCompletableFuture().join() == storage.get()
                    && server.get("store").toCompletableFuture().join() == storage.get()
                    && clientManager.get("store").toCompletableFuture().join() == local.get(),
                    "管理器 get 绕过了本端注册表");
            manual(serverManager, clientManager);
            check(server.storages().containsKey(List.of("retry")) && server.fileRegistry().has("manual"),
                    "管理器手动登记未同步到 getRegistry()");
            manualFactories(clientManager, client);
            server.registerStorage("idle", NeverUsed.class);
            server.registerStorage("waiting", Waiting.class);
            var waiting = server.storages().get(List.of("waiting")).bridges().get("waitForReply");
            var suspended = waiting.call(first, null, null).toCompletableFuture();
            check(!suspended.isDone(), "异步桥未保留执行结果");
            suspended.cancel(false);
            ServerAccountManager.Lifecycle.stop();
            check(Waiting.stops.get() == 0, "等待者取消时提前释放实际在途方法");
            Waiting.result.complete(request);
            check(Waiting.stops.get() == 1, "异步桥完成后未释放已停止的实例");
            expectFailure(ServerAccountManager::getInstance);
            expectFailure(serverManager::storages);
            expectFailure(server::storages);
            expectFailure(() -> oldHandle.provider().getHandle(second, "store", request));
            expectFailure(() -> serverManager.get("store").toCompletableFuture().join());
            expectFailure(storage::get);
            expectFailure(() -> storage.bridges().get("read").call(first, request, null).toCompletableFuture().join());
            expectFailure(() -> storage.bakes().get("bake").bake(port));
            expectFailure(() -> storage.defaultFiles().get("build").create(writer));
            check(released.get() == 1 && ClientManager.getInstance().getRegistry() == client, "关服误释放客户端");
            ServerAccountManager.Lifecycle.start();
            var next = ServerAccountManager.getInstance().getRegistry();
            check(next != server && !next.storages().containsKey(List.of("retry")) && created.get() == 2,
                    "重启继承了旧实例或手动登记项");
            check(next.handles().get("store").provider().getHandle(second, "store", request) == issued
                    && created.get() == 2, "新运行时未重新装配句柄或提前创建了存储");
            next.storages().get(List.of("store")).defaultFiles().get("build").create(writer);
            check(created.get() == 3 && initialized.get() == 3, "重开世界未重新初始化");
        } finally {
            ServerAccountManager.Lifecycle.stop();
            ClientManager.Lifecycle.stop();
        }
        expectFailure(ClientManager::getInstance);
        expectFailure(ServerAccountManager::getInstance);
        check(released.get() == 3, "已加载实例未按端释放");
        dedicated();
        invalidDeclarations();
        System.out.println("DatabaseRegistrationCheck passed");
    }

    private static void selection(DatabaseRegistry client, DatabaseRegistry server) {
        check(client.storages().get(List.of("selected")).type() == ClientType.class
                && server.storages().get(List.of("selected")).type() == CommonType.class,
                "不同端没有独立选版");
        var store = server.storages().get(List.of("store"));
        check(store.type() == Store.class && !server.storages().containsKey(List.of("unversioned")), "版本过滤失败");
        check(List.copyOf(store.bakes().keySet()).equals(List.of("summary", "bake"))
                && store.defaultFiles().keySet().equals(Set.of("build", "another"))
                && store.bridges().keySet().equals(Set.of("read", "watch")), "下属方法丢失或登记了继承方法");
        check(!store.bridges().get("read").needsDirtyMark() && store.bridges().get("watch").needsDirtyMark(),
                "脏标记参数识别错误");
        var handle = client.handles().get("store");
        check(handle.localOnly() && handle.provider().getHandle(first, "store", request) == issued,
                "同键的存储影响了独立句柄");
        var serverHandle = server.handles().get("store");
        check(!serverHandle.localOnly() && serverHandle.provider().getHandle(second, "store", request) == issued,
                "服务端句柄未独立选版或继承了落选版本的限制");
        check(!client.handles().containsKey("short") && !server.handles().get("short").localOnly()
                && server.handles().get("short").provider().getHandle(second, "short", null) == issued, "短句柄分端错误");
        check(loaded.get() == 0 && created.get() == 0 && initialized.get() == 0 && queued.get() == null,
                "扫描、装配、查询或签发提前初始化了业务类");
        check(server.fileRegistry().has("demo") && server.storages().get(List.of("root_file/demo")).type() == Flat.class,
                "文件模块路径与顶层键冲突");
        var folder = server.storages().get(List.of("root_file", "demo"));
        folder.defaultFiles().get("declare").create(writer);
        check(folder.get() instanceof Folder, "文件模块注册丢失");
    }

    private static void concurrentUse(DatabaseRegistry.Storage entry) throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var gate = new CountDownLatch(1);
            var pending = new CompletableFuture<?>[48];
            for (int i = 0; i < pending.length; i++) {
                final int branch = i % 3;
                pending[i] = CompletableFuture.runAsync(() -> {
                    try {
                        gate.await();
                    } catch (InterruptedException e) {
                        throw new AssertionError(e);
                    }
                    switch (branch) {
                        case 0 -> entry.bakes().get("bake").bake(port);
                        case 1 -> entry.defaultFiles().get("build").create(writer);
                        case 2 -> check(entry.bridges().get("read").call(first, request, null)
                                .toCompletableFuture().join() == request, "普通桥丢失返回值");
                    }
                }, executor);
            }
            gate.countDown();
            CompletableFuture.allOf(pending).get(5, TimeUnit.SECONDS);
        }
        check(queued.get() != null, "烘焙函数未收到端口");
        queued.get().bake(port);
        var mark = new DirtyMarkTransfer();
        check(entry.bridges().get("watch").call(second, request, mark).toCompletableFuture().join() == request
                && mark.isDirty(), "监听桥未使用传入的脏标记");
        check(created.get() == 1 && initialized.get() == 1 && loaded.get() == 1
                && receivers.size() == 1 && receivers.contains(entry.get()), "同一路径多次构造或初始化");
        System.out.println("Database shared lazy owner passed: 48 concurrent calls, three kinds and both bridge signatures");
    }

    private static void manual(DatabaseRegistry server, DatabaseRegistry client) {
        expectFailure(() -> server.registerStorage("copy", BadBridge.class));
        check(!server.storages().containsKey(List.of("copy")), "无效方法留下了部分声明");
        server.registerStorage("copy", Store.class);
        var copy = server.storages().get(List.of("copy"));
        var scanned = server.storages().get(List.of("store"));
        check(List.copyOf(copy.bakes().keySet()).equals(List.copyOf(scanned.bakes().keySet()))
                && copy.defaultFiles().keySet().equals(scanned.defaultFiles().keySet())
                && copy.bridges().keySet().equals(scanned.bridges().keySet())
                && !copy.bridges().get("read").needsDirtyMark() && copy.bridges().get("watch").needsDirtyMark(),
                "手动登记与自动扫描的下属方法声明不一致");
        server.registerStorage("retry", Retry.class);
        expectFailure(() -> server.registerStorage("retry", Store.class));
        server.fileRegistry().register("manual", Folder.class);
        check(server.fileRegistry().has("manual") && !client.fileRegistry().has("manual"), "手动登记跨端泄漏");
        expectFailure(() -> server.fileRegistry().register("manual", Folder.class));
        expectFailure(() -> server.fileRegistry().register("../bad", Folder.class));
        var retry = server.storages().get(List.of("retry")).bridges().get("retry");
        check(Retry.attempts == 0 && !client.storages().containsKey(List.of("retry")), "手动登记提前初始化");
        expectFailure(() -> retry.call(first, request, null).toCompletableFuture().join());
        check(retry.call(first, request, null).toCompletableFuture().join() == request && Retry.attempts == 2,
                "首次初始化失败后未重试");
    }

    private static void manualFactories(DatabaseRegistry manager, DatabaseRegistry registry) {
        var attempts = new AtomicInteger();
        registry.registerStorage("explicit", NeverUsed.class);
        var obsolete = registry.storages().get(List.of("explicit"));
        manager.registerFactory("explicit", () -> { throw new AssertionError("替换过的工厂被调用"); });
        expectFailure(obsolete::get);
        registry.registerFactory("explicit", () -> { attempts.incrementAndGet(); return new Base(); });
        manager.registerHandle("manual", (table, key, input) -> issued);
        check(attempts.get() == 0 && registry.handles().get("manual").provider()
                .getHandle(first, "manual", null) == issued, "手动登记提前创建或句柄未登记");
        var firstLoad = manager.get("explicit");
        var secondLoad = registry.get("explicit");
        check(firstLoad.toCompletableFuture().join() == secondLoad.toCompletableFuture().join()
                && attempts.get() == 1, "管理器与注册表的工厂未合并");
        expectFailure(() -> manager.registerFactory("explicit", Base::new));
        expectFailure(() -> registry.registerFactory("store", Base::new));
        expectFailure(() -> manager.get("missing").toCompletableFuture().join());
        var retries = new AtomicInteger();
        registry.registerFactory("retryFactory", () -> {
            if (retries.incrementAndGet() == 1) throw new IllegalStateException("首次构造失败");
            return new Base();
        });
        expectFailure(() -> manager.get("retryFactory").toCompletableFuture().join());
        check(registry.get("retryFactory").toCompletableFuture().join() instanceof Base && retries.get() == 2,
                "失败的手动工厂没有重试");
        System.out.println("Both read-only managers use the same abstract base and their own DatabaseRegistry");
    }

    private static void dedicated() throws Exception {
        var rules = RegistryScan.rules();
        RegistryScan.scan(VersionRegistrationCheck.read(ClientType.class, CommonType.class, ShortHandle.class),
                Dist.DEDICATED_SERVER, "dedicated", rules);
        var thread = Thread.currentThread();
        var loader = thread.getContextClassLoader();
        thread.setContextClassLoader(new ClassLoader(loader) {
            @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
                if (name.equals(ClientType.class.getName())) throw new AssertionError("独立服加载了客户端类");
                return super.loadClass(name);
            }
        });
        try {
            RegistryScan.registerMembers(rules, Dist.DEDICATED_SERVER);
            ServerAccountManager.Lifecycle.start();
            check(ServerAccountManager.getInstance().getRegistry().storages().get(List.of("selected")).type() == CommonType.class,
                    "独立服选择了客户端类型");
            expectFailure(ClientManager.Lifecycle::start);
        } finally {
            ServerAccountManager.Lifecycle.stop();
            ClientManager.Lifecycle.stop();
            thread.setContextClassLoader(loader);
        }
    }

    @Version("1") @RegisterDatabase("bad")
    static class StaticFile extends Base { @RegisterDefaultFile static void build(ConfigWriter writer) {} }

    @Version("1") @RegisterDatabase("bad")
    static class Escape extends Base { @Bake(product = "../file") DataObject prepare(BakePort port) { return null; } }

    @Version("1") @RegisterDatabase(value = "bad", side = Side.SERVER)
    static class WrongSide extends Base { @Bake(product = "client/file") DataObject prepare(BakePort port) { return null; } }

    @Version("1") @RegisterDatabase("bad")
    static class Nested extends Base { @Bake(product = "server/extra/file") DataObject prepare(BakePort port) { return null; } }

    @Version("1") @RegisterDatabase("bad")
    static class NoProduct extends Base { @Bake(product = "") DataObject prepare(BakePort port) { return null; } }

    @Version("1") @RegisterDatabase("bad")
    static class VoidBake extends Base { @Bake(product = "test.json") void prepare(BakePort port) {} }

    @Version("1") @RegisterDatabase("bad")
    static class AsyncBake extends Base {
        @Bake(product = "test.json") CompletionStage<DataObject> prepare(BakePort port) { return null; }
    }

    @Version("1") @RegisterDatabase("bad")
    static class BlankBakeKey extends Base {
        @Bake(value = "   ", product = "test.json") DataObject prepare(BakePort port) { return null; }
    }

    @Version("1") @RegisterDatabase("bad")
    static class MultipleBakeKeys extends Base {
        @Bake(value = {"first", "second"}, product = "test.json") DataObject prepare(BakePort port) { return null; }
    }

    @Version("1") @RegisterDatabase("bad")
    static class DuplicateBakeKey extends Base {
        @Bake(value = "report", product = "first.json") DataObject create(BakePort port) { return null; }
        @Bake(product = "second.json") DataObject report(BakePort port) { return null; }
    }

    @Version("1") @RegisterDatabase("bad")
    static class BakeInterfaceConflict extends Base implements BakeFunction {
        @Override public void bake(BakePort port) {}
        @Bake(value = "bake", product = "test.json") DataObject prepare(BakePort port) { return null; }
    }

    @Version("1") @RegisterDatabase("bad")
    static class BadFile extends Base { @RegisterDefaultFile boolean create(ConfigWriter writer) { return false; } }

    @Version("1") @RegisterDatabase("bad")
    static class BadBridge extends Base {
        @RegisterDataBridge CompletionStage<String> wrong(DataTable table, DataObject data) { return null; }
    }

    @Version("1") @RegisterDatabase("bad")
    static class BadOrder extends Base {
        @RegisterDataBridge CompletionStage<DataObject> wrong(DataObject data, DataTable table) { return null; }
    }

    @Version("1") @RegisterDatabase("bad")
    static class Duplicate extends Base {
        @RegisterDataBridge("key") CompletionStage<DataObject> x(DataTable t, DataObject d) { return null; }
        @RegisterDataBridge("key") CompletionStage<DataObject> y(DataTable t, DataObject d) { return null; }
    }

    @Version("1") @RegisterDatabase("bad")
    static class TwoRoles extends Base { @RegisterDataBridge @RegisterDefaultFile void mixed(ConfigWriter writer) {} }

    @Version("1") @RegisterDataHandle("bad")
    static class BadHandle { DataHandle getHandle(DataTable t, DataObject data) { return null; } }

    @Version("1") @RegisterDatabase("bad")
    static class NoConstructor extends Base { NoConstructor(int ignored) {} }

    @Version("1") @RegisterDatabase("bad")
    static class WrongWriter extends Base { @RegisterDefaultFile void build(Side side) {} }

    @Version("1") @RegisterDatabase("bad")
    static class Synchronous extends Base {
        @RegisterDataBridge DataObject bad(DataTable table, DataObject data) { return data; }
    }

    private static void invalidDeclarations() throws Exception {
        for (Class<?> type : List.of(StaticFile.class, BadFile.class, BadBridge.class, BadOrder.class,
                Duplicate.class, TwoRoles.class, BadHandle.class, Losing.class, NoConstructor.class,
                WrongWriter.class, Synchronous.class, Escape.class, WrongSide.class, Nested.class, NoProduct.class,
                VoidBake.class, AsyncBake.class, BlankBakeKey.class, MultipleBakeKeys.class,
                DuplicateBakeKey.class, BakeInterfaceConflict.class)) {
            var rules = RegistryScan.rules();
            RegistryScan.scan(VersionRegistrationCheck.read(type), Dist.CLIENT, "bad", rules);
            var problem = expectFailure(() -> RegistryScan.registerMembers(rules, Dist.CLIENT));
            check(problem.getCause() instanceof IllegalArgumentException
                    && problem.getCause().getMessage().contains(type.getName()), "错误未定位到非法声明 " + problem);
        }
        System.out.println("Database registration rejects invalid owners, signatures, duplicate keys and multiple roles");
    }

    private static RuntimeException expectFailure(Runnable operation) {
        try { operation.run(); }
        catch (RuntimeException expected) { return expected; }
        throw new AssertionError("应当拒绝该操作");
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}

package org.blackhuhu.commandsystem.api;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLPaths;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.FileModule;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.RegisterFileMethod;
import org.blackhuhu.commandsystem.api.database.RegistrationPath;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemFiles;
import org.blackhuhu.commandsystem.api.database.command_system.FileRegistration;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.auto_register.control_pack.ControlPackImpl;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.register_list.DatabaseMethodRegister;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.PackFixtures;
import org.blackhuhu.commandsystem.subsystem.database.client.ClientDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.file_source.FileDatabase;
import org.blackhuhu.commandsystem.subsystem.database.server.DatabaseSession;
import org.blackhuhu.commandsystem.subsystem.database.server.ServerDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.blackhuhu.commandsystem.subsystem.database.FileSystemModule.filesOf;

/** 用实际扫描结果和两个独立文件根验证从数据库到父、子模块的整条调用链。 */
final class FileModuleCheck {
    private static final DataObjectCodec CODEC = DataObjectTypeRegister.builtins().create();
    private static final DataObject EMPTY = CODEC.builder().build();
    private static final AtomicInteger CREATED = new AtomicInteger();
    private static final CompletableFuture<PackUi> WARMED = new CompletableFuture<>();

    @Version("1") @RegisterFileMethod(parent = CommandSystemFiles.KEY, key = LocalFiles.KEY, side = Side.COMMON)
    public static final class LocalFiles extends FileDatabase {
        public static final class Layout implements FileRegistration {
            @Override public RegistrationPath directory(RegistrationPath parent) {
                return new RegistrationPath(parent, "local_files");
            }
        }

        static final String KEY = "localUI";
    }

    private abstract static class Child implements Module {
        final int id = CREATED.incrementAndGet();
        final CompletableFuture<DataObject> pending = new CompletableFuture<>();
        int initialized;
        int saved;

        @Override public void init(DataObject data) { initialized++; }
        @Override public void saveOnRelease() { saved++; }
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
        @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) { return Optional.empty(); }
        @Override public boolean release(String key) { return false; }
    }

    @Version("1") @RegisterFileMethod(parent = "localUI", key = "ui", side = Side.SERVER)
    private static final class Previous extends Child {
        @DataGetter(key = "removed", side = Side.SERVER)
        DataObject removed(DataObject args) { throw new AssertionError("旧版方法不能执行"); }
    }

    @Version("2") @RegisterFileMethod(parent = "localUI", key = "ui", side = Side.SERVER)
    private static final class ConfigUi extends Child {
        @DataGetter(key = "state/<name>", side = Side.COMMON)
        private DataObject state(DataObject args, DirtyMarkTransfer dirty) {
            check(initialized != 0, "读取前应初始化子项");
            return args.with("instance", id);
        }

        @DataGetter(key = "pending", side = Side.SERVER)
        private CompletionStage<DataObject> pending(DataObject args) { return pending; }

        @DataGetter(key = "pages/<name>.html", side = Side.SERVER)
        private DataObject page(FileSource.Snapshot file) { return EMPTY.with("body", new String(file.bytes(), UTF_8)); }
    }

    @Version("1") @RegisterFileMethod(parent = "controlPack", key = "ui", side = Side.SERVER)
    private static final class PackUi extends Child {
        final AtomicInteger calls = new AtomicInteger();
        int statusCalls;

        @DataGetter(key = "status", side = Side.COMMON)
        private DataObject status(DataObject args) {
            statusCalls++;
            return EMPTY;
        }

        @DataGetter(key = "instance", side = Side.SERVER)
        private DataObject instance(DataObject args, DirtyMarkTransfer dirty) {
            return args.with("instance", id);
        }

        @Bake(persistent = false) @DataGetter(key = "pages/<name>.html", side = Side.SERVER)
        private DataObject page(FileSource.Snapshot file) {
            check(initialized != 0, "预热前应初始化子项");
            calls.incrementAndGet();
            WARMED.complete(this);
            return EMPTY.with("body", new String(file.bytes(), UTF_8));
        }

        @DataGetter(key = "pending", side = Side.SERVER)
        private CompletionStage<DataObject> pending(DataObject args) { return pending; }
    }

    @Version("1") @RegisterFileMethod(parent = "controlPack", key = "absent", side = Side.SERVER)
    private static final class Absent extends Child {
        @Bake @DataGetter(key = "missing/<name>.txt", side = Side.SERVER)
        DataObject absent(FileSource.Snapshot file) { throw new AssertionError("不存在的文件不能触发烘焙"); }
    }

    @Version("1") @RegisterFileMethod(parent = "localUI", key = "other", side = Side.SERVER)
    private static final class Conflict extends Child {
        @DataGetter(key = "state/<id>", side = Side.SERVER)
        DataObject duplicate(FileSource.Snapshot file) { throw new AssertionError("同形路径不能登记"); }
    }

    static void run() throws Exception {
        Path game = Files.createTempDirectory("file-module-check-");
        try {
            FMLPaths.loadAbsolutePaths(game);
            conflict();
            var bridge = scan(LocalFiles.class, ControlPackImpl.class, Previous.class, ConfigUi.class,
                    PackUi.class, Absent.class);
            try (var server = new ServerDatabaseRegistryImpl()) {
                bridge.install(Side.SERVER, server);
                server.init(EMPTY);
                Path root = game.resolve("config/command_system");
                for (String folder : new String[]{"local_files/pages", "custom/A/server/pages", "custom/B/server/pages"}) {
                    Files.writeString(Files.createDirectories(root.resolve(folder)).resolve("main.html"), folder);
                }
                PackFixtures.install(server, root, "A", "B");
                var db = account(server);
                lifecycle(db);
                packs(db);
                network(bridge, server, db);
                var other = account(server);
                check(filesOf(other).get(LocalFiles.KEY, FileModule.class).orElseThrow().get("ui", Module.class).orElseThrow()
                        != filesOf(db).get(LocalFiles.KEY, FileModule.class).orElseThrow().get("ui", Module.class).orElseThrow(),
                        "不同账号的同名子项不能共用实例");
            }
        } finally {
            try (var paths = Files.walk(game)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private static ServerDatabaseRegistry account(ServerDatabaseRegistryImpl server) {
        UUID player = UUID.randomUUID(), account = UUID.randomUUID();
        PackFixtures.connect(server, player);
        server.putAccount(account, EMPTY.with("playerId", player).with("accountId", account)
                .with(ControlPack.ACCOUNT_FIELD, "custom:A"));
        return server.forPlayer(player);
    }

    private static void lifecycle(ServerDatabaseRegistry db) throws Exception {
        reject(db.read("localUI:removed", EMPTY));
        reject(db.read("localUI:ui/state/main", EMPTY));
        check(!db.has("ui", Module.class) && !filesOf(db).release(LocalFiles.KEY), "子项不占用数据库前缀，无效读取不构造父项");
        var root = filesOf(db).get(LocalFiles.KEY, FileModule.class).orElseThrow();
        check(root.has("ui", Module.class) && root.get("ui", FileSource.class).isEmpty()
                && !root.release("ui") && CREATED.get() == 0, "类型筛选、未命中及释放检查不构造子项");
        var data = get(db.read("localUI:state/main", EMPTY));
        var ui = (ConfigUi) root.get("ui", Module.class).orElseThrow();
        check(data.getString("name").equals("main") && data.getInt("instance") == ui.id && ui.initialized == 1
                && filesOf(db).get(LocalFiles.KEY, FileModule.class).orElseThrow().get("ui", Module.class).orElseThrow() == ui,
                "读取和不同父视图的直接查询共享已初始化的胜出子项");
        var pending = db.read("localUI:pending", EMPTY);
        try {
            check(!pending.toCompletableFuture().isDone() && !root.release("ui") && !filesOf(db).release(LocalFiles.KEY)
                    && ui.saved == 0, "挂起的子项调用必须同时占用父子句柄");
        } finally {
            ui.pending.complete(EMPTY);
        }
        get(pending);
        check(root.release("ui") && ui.saved == 1, "调用结束后应保存并释放子项");
        var next = (ConfigUi) root.get("ui", Module.class).orElseThrow();
        check(next != ui && get(db.read("localUI:state/main", EMPTY)).getInt("instance") == next.id,
                "直接查询重建后，路径必须调用新实例");
        check(filesOf(db).release(LocalFiles.KEY) && next.saved == 1, "释放父项应同时保存下属实例");
        check(get(db.read("localUI:state/main", EMPTY)).getInt("instance") != next.id,
                "从读取路径重建父项后不能复用已释放的子项");
    }

    private static void packs(ServerDatabaseRegistry db) throws Exception {
        var config = filesOf(db).get(LocalFiles.KEY, FileModule.class).orElseThrow().get("ui", Module.class).orElseThrow();
        int before = CREATED.get();
        var root = filesOf(db).get(ControlPack.KEY, ControlPack.class).orElseThrow();
        var a = get(WARMED);
        String path = "controlPack:pages/main.html";
        check(get(db.read(path, EMPTY)).getString("body").equals("custom/A/server/pages")
                && a.calls.get() == 1 && root.get("ui", Module.class).orElseThrow() == a && CREATED.get() == before + 1,
                "父项预热仅创建匹配文件的子项，按需读取与直接查询复用它");
        var refreshed = new AtomicReference<CompletionStage<DataObject>>();
        var dirty = new DirtyMarkTransfer(() -> refreshed.set(db.read("controlPack:instance", EMPTY)));
        check(get(db.read("controlPack:instance", EMPTY, dirty)).getInt("instance") == a.id, "应先监听旧包子项");
        var pending = db.read("controlPack:pending", EMPTY);
        try {
            check(!pending.toCompletableFuture().isDone(), "旧包请求应仍在运行");
            db.selectControlPack("custom:B");
            check(dirty.isDirty() && refreshed.get() != null, "切换控制包应通知旧包的监听者");
            var b = (PackUi) root.get("ui", Module.class).orElseThrow();
            check(get(refreshed.get()).getInt("instance") == b.id && b != a, "回调立即发起的读取应复用新包子项");
            check(get(db.read(path, EMPTY)).getString("body").equals("custom/B/server/pages")
                    && filesOf(db).get(ControlPack.KEY, ControlPack.class).orElseThrow().get("ui", Module.class).orElseThrow() != a,
                    "换包后同名文件和子项应来自新包");
        } finally {
            a.pending.complete(EMPTY);
        }
        reject(pending);
        check(get(db.read("localUI:pages/main.html", EMPTY)).getString("body").equals("local_files/pages")
                && filesOf(db).get(LocalFiles.KEY, FileModule.class).orElseThrow().get("ui", Module.class).orElseThrow() == config,
                "选包不改变普通配置根的同名路径和子项实例");
    }

    /** 两个同步请求都已执行，在服务端下一次 tick 发送结果之前换包。 */
    private static void network(DatabaseMethodRegister bridge, ServerDatabaseRegistryImpl server,
                                ServerDatabaseRegistry db) throws Exception {
        UUID player = db.account().get(ServerDatabaseRegistry.PLAYER_ID, UUID.class);
        var requests = new ArrayDeque<byte[]>();
        try (var client = new ClientDatabaseRegistryImpl(CODEC, packet -> requests.add(CODEC.encode(packet)));
             var session = new DatabaseSession(server, player, CODEC, packet -> client.receive(CODEC.decode(CODEC.encode(packet))))) {
            bridge.install(Side.CLIENT, client);
            client.init(EMPTY);
            check(server.isCommon("localUI:state/main") && client.supportsWatch("localUI:state/main")
                    && !server.isCommon("controlPack:pages/main.html") && !client.supportsWatch("controlPack:pages/main.html"),
                    "只有公开的业务路径能生成跨端代理");
            session.tick();
            var old = (PackUi) filesOf(db).get(ControlPack.KEY, ControlPack.class).orElseThrow().get("ui", Module.class).orElseThrow();
            var status = client.read("controlPack:status", EMPTY);
            var config = client.read("localUI:state/main", EMPTY);
            while (!requests.isEmpty()) session.receive(CODEC.decode(requests.remove()));
            check(old.statusCalls == 1 && !status.toCompletableFuture().isDone() && !config.toCompletableFuture().isDone(),
                    "旧包的同步读取已执行，两个请求都尚未交付");
            db.selectControlPack("custom:A");
            session.tick();
            reject(status);
            check(get(config).getString("name").equals("main"), "换包不能中断配置根的在途请求");
            var fresh = client.read("controlPack:status", EMPTY);
            while (!requests.isEmpty()) session.receive(CODEC.decode(requests.remove()));
            session.tick();
            check(get(fresh).values().isEmpty() && old.statusCalls == 1, "新请求应由新包子项正常响应");
        }
    }

    private static void conflict() throws Exception {
        var bridge = scan(LocalFiles.class, ConfigUi.class, Conflict.class);
        try (var table = new DatabaseRegistryImpl()) {
            try {
                bridge.install(Side.SERVER, table);
                throw new AssertionError("同一文件根的不同子项不能占用同形路径");
            } catch (IllegalArgumentException expected) {
                check(!table.has(LocalFiles.KEY, Module.class) && !table.isCommon("localUI:state/main"),
                        "冲突时整个文件根都不应发布");
            }
        }
    }

    private static DatabaseMethodRegister scan(Class<?>... types) throws Exception {
        var bridge = new DatabaseMethodRegister();
        AutoRegistry.scan(VersionRegistrationCheck.read(types), Dist.CLIENT, "test", Map.of(
                RegisterDatabase.class.getName(), bridge, RegisterFileMethod.class.getName(), bridge));
        return bridge;
    }

    private static <T> T get(CompletionStage<T> stage) throws Exception {
        return stage.toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    private static void reject(CompletionStage<?> stage) throws Exception {
        try {
            get(stage);
            throw new AssertionError("无效或过期的读取不能成功");
        } catch (ExecutionException failure) {
            check(failure.getCause() instanceof Exception, "拒绝读取应保留原因");
        } catch (CancellationException expired) {
            // 文件根失效可以直接取消该阶段。
        }
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}

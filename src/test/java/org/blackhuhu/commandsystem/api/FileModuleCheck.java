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
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemFiles;
import org.blackhuhu.commandsystem.api.database.command_system.FileRegistration;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.register_list.DatabaseMethodRegister;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.file_source.FileDatabase;
import org.blackhuhu.commandsystem.subsystem.database.server.ServerDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;

import java.nio.file.Files;
import java.nio.file.Path;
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

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.blackhuhu.commandsystem.subsystem.database.FileSystemModule.filesOf;

/** 用实际扫描结果验证从数据库到文件根和子模块的调用链。 */
final class FileModuleCheck {
    private static final DataObjectCodec CODEC = DataObjectTypeRegister.builtins().create();
    private static final DataObject EMPTY = CODEC.builder().build();
    private static final AtomicInteger CREATED = new AtomicInteger();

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

        @DataGetter(key = "pages/<name>.txt", side = Side.SERVER)
        private DataObject page(FileSource.Snapshot file) { return EMPTY.with("body", new String(file.bytes(), UTF_8)); }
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
            var bridge = scan(LocalFiles.class, Previous.class, ConfigUi.class);
            try (var server = new ServerDatabaseRegistryImpl()) {
                bridge.install(Side.SERVER, server);
                server.init(EMPTY);
                Path root = game.resolve("config/command_system");
                Files.writeString(Files.createDirectories(root.resolve("local_files/pages")).resolve("main.txt"), "content");
                var db = account(server);
                lifecycle(db);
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
        server.putAccount(account, EMPTY.with("playerId", player).with("accountId", account));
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
        check(get(db.read("localUI:pages/main.txt", EMPTY)).getString("body").equals("content"),
                "文件处理方法应使用已登记的根");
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

package org.blackhuhu.commandsystem.api;

import net.neoforged.api.distmarker.Dist;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.RegisterFileMethod;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemFiles;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.register_list.DatabaseMethodRegister;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;

/** 使用 FML 实际扫描结果验证版本选择、延迟加载、读取与烘焙签名及客户端代理声明。 */
public final class DatabaseBridgeCheck {
    private static int created;

    private static final class TrackingLoader extends ClassLoader {
        final Set<String> requested = ConcurrentHashMap.newKeySet();

        TrackingLoader(ClassLoader parent) {
            super(parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.startsWith(DatabaseBridgeCheck.class.getName() + "$")) requested.add(name);
            return super.loadClass(name, resolve);
        }
    }

    private abstract static class Storage implements Module {
        final int id = ++created;
        DataObject initial;
        @Override public void init(DataObject data) { initial = data; }
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
        @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) { return Optional.empty(); }
        @Override public void saveOnRelease() {}
        @Override public boolean release(String key) { return false; }
    }

    /** 测试通过父类和 Indexed 间接实现 FileSource，装配期间不应访问任何文件。 */
    private abstract static class Files extends Storage implements FileSource.Indexed {
        @Override public Iterable<String> fileKeys() { throw new AssertionError("登记时不能枚举文件"); }
        @Override public CompletionStage<Snapshot> readFile(String key, DirtyMarkTransfer dirty) {
            throw new AssertionError("登记时不能读取文件");
        }
        @Override public <T> CompletionStage<T> bakeFile(String key, Cache.Baker<Snapshot, T> baker,
                                                         DirtyMarkTransfer dirty) {
            throw new AssertionError("登记时不能烘焙文件");
        }
        @Override public void unwatchFile(String key, DirtyMarkTransfer dirty) {}
    }

    @Version("1") @RegisterFileMethod(parent = CommandSystemFiles.KEY, key = "files", side = Side.COMMON)
    private static final class UnusedFiles extends Files {
        @Bake @DataGetter(key = "docs/**/<name>.txt", side = Side.SERVER)
        private DataObject one(Snapshot file) { throw new AssertionError("未访问的来源不预热"); }

        @Bake(preload = false, persistent = false, version = 2)
        @DataGetter(key = "preview/<name>.txt", side = Side.CLIENT)
        private DataObject two(Snapshot file) { throw new AssertionError("未访问的来源不预热"); }

        @DataGetter(key = "license.txt", side = Side.SERVER)
        private DataObject three(Snapshot file) { throw new AssertionError("未访问的来源不读取"); }
    }

    @Version("1") @RegisterDatabase(key = "role", side = Side.COMMON)
    private static final class Old extends Storage {
        @DataGetter(key = "removed", side = Side.COMMON)
        private DataObject removed(DataObject args) { throw new AssertionError("旧版方法不能执行"); }
    }

    @Version("2") @RegisterDatabase(key = "role", side = Side.CLIENT)
    private static final class Local extends Storage {
        @DataGetter(key = "local", side = Side.CLIENT)
        private DataObject local(DataObject args) { return args.with("local", true); }

        @DataGetter(key = "inside:local", side = Side.CLIENT)
        private DataObject nested(DataObject args) { return local(args); }
    }

    @Version("3") @RegisterDatabase(key = "role", side = Side.SERVER)
    private static final class Remote extends Storage {
        @DataGetter(key = "plain", side = Side.SERVER)
        private DataObject plain(DataObject args) {
            check(initial != null && args.values().isEmpty(), "读取前必须初始化，且不能注入账号字段");
            return args.with("id", id);
        }

        @DataGetter(key = "watch", side = Side.COMMON)
        private DataObject watch(DataObject args, DirtyMarkTransfer dirty) {
            return args.with("watch", dirty != null);
        }

        @DataGetter(key = "async", side = Side.COMMON)
        private CompletionStage<DataObject> async(DataObject args) {
            return CompletableFuture.completedFuture(plain(args));
        }

        @DataGetter(key = "asyncWatch", side = Side.COMMON)
        private CompletionStage<DataObject> asyncWatch(DataObject args, DirtyMarkTransfer dirty) {
            return CompletableFuture.completedFuture(watch(args, dirty));
        }

        @DataGetter(key = "actors/<id>/health", side = Side.COMMON)
        private DataObject health(DataObject args, DirtyMarkTransfer dirty) { return watch(args, dirty); }

        @DataGetter(key = "actors/admin/health", side = Side.SERVER)
        private DataObject admin(DataObject args) { return args.with("admin", true); }

        @DataGetter(key = "actors/<name>/<kind>.txt", side = Side.SERVER)
        private DataObject text(DataObject args) { return args; }

        @DataGetter(key = "actors/<owner>/<log_name>.log.txt", side = Side.SERVER)
        private DataObject log(DataObject args) { return args; }

        @DataGetter(key = "actors/<who>/<field>", side = Side.SERVER)
        private DataObject field(DataObject args) { return args; }

        @DataGetter(key = "records/**/<name>.html", side = Side.SERVER)
        private DataObject record(DataObject args) { return args; }
    }

    @Version("1") @RegisterDatabase(key = "collision", side = Side.CLIENT)
    private static final class ClientPaths extends Storage {
        @DataGetter(key = "<name>/health", side = Side.CLIENT)
        DataObject local(DataObject args, DirtyMarkTransfer dirty) { return args; }
    }

    @Version("2") @RegisterDatabase(key = "collision", side = Side.SERVER)
    private static final class ServerPaths extends Storage {
        @DataGetter(key = "first", side = Side.COMMON)
        DataObject first(DataObject args, DirtyMarkTransfer dirty) { return args; }

        @DataGetter(key = "<id>/health", side = Side.COMMON)
        DataObject other(DataObject args) { return args; }
    }

    @Version("1") @RegisterDatabase(key = "secret", side = Side.SERVER)
    private static final class ServerOnly extends Storage {
        @DataGetter(key = "public", side = Side.COMMON)
        private DataObject read(DataObject args, DirtyMarkTransfer dirty) { return args; }

        @DataGetter(key = "watch", side = Side.COMMON)
        private DataObject watch(DataObject args) { return args; }

        @Bake
        private CompletionStage<Void> prepare(Cache cache) {
            throw new AssertionError("没有实际访问的存储不能触发烘焙");
        }
    }

    @Version("1") @RegisterDatabase(key = "bad", side = Side.SERVER)
    private static final class Account extends Storage {
        @DataGetter(key = "a", side = Side.SERVER)
        DataObject a(DataObject account, DataObject args) { return args; }
    }

    @Version("1") @RegisterDatabase(key = "bad", side = Side.SERVER)
    private static final class AccountWatch extends Storage {
        @DataGetter(key = "a", side = Side.SERVER)
        DataObject a(DataObject account, DataObject args, DirtyMarkTransfer dirty) { return args; }
    }

    @Version("1") @RegisterDatabase(key = "bad", side = Side.SERVER)
    private static final class Static extends Storage {
        @DataGetter(key = "a", side = Side.SERVER)
        static DataObject a(DataObject args) { return args; }
    }

    @Version("1") @RegisterDatabase(key = "bad", side = Side.SERVER)
    private static final class WrongReturn extends Storage {
        @DataGetter(key = "a", side = Side.SERVER)
        CompletionStage<String> a(DataObject args) { return CompletableFuture.completedFuture("bad"); }
    }

    @Version("1") @RegisterDatabase(key = "bad", side = Side.COMMON)
    private static final class ExportFile extends Storage {
        @DataGetter(key = "file", side = Side.COMMON)
        CompletionStage<FileSource.Snapshot> readFile(String key, DirtyMarkTransfer dirty) {
            throw new AssertionError("文件快照不能导出为跨端业务读取");
        }
    }

    @Version("1") @RegisterDatabase(key = "bad", side = Side.SERVER)
    private static final class Raw extends Storage {
        @SuppressWarnings("rawtypes")
        @DataGetter(key = "a", side = Side.SERVER)
        CompletionStage a(DataObject args) { return CompletableFuture.completedFuture(args); }
    }

    @Version("1") @RegisterDatabase(key = "bad", side = Side.SERVER)
    private static final class WrongSide extends Storage {
        @DataGetter(key = "a", side = Side.CLIENT)
        DataObject a(DataObject args) { return args; }
    }

    @Version("1") @RegisterDatabase(key = "bad", side = Side.SERVER)
    private static final class Duplicate extends Storage {
        @DataGetter(key = "a", side = Side.SERVER)
        DataObject a(DataObject args) { return args; }
        @DataGetter(key = "a", side = Side.COMMON)
        CompletionStage<DataObject> b(DataObject args) { return CompletableFuture.completedFuture(args); }
    }

    @Version("1") @RegisterDatabase(key = "bad:key", side = Side.SERVER)
    private static final class InvalidKey extends Storage {}

    @Version("1") @RegisterDatabase(key = "bad", side = Side.SERVER)
    private static final class StaticBake extends Storage {
        @Bake static CompletionStage<Void> prepare(Cache cache) { return CompletableFuture.completedFuture(null); }
    }

    @Version("1") @RegisterDatabase(key = "bad", side = Side.SERVER)
    private static final class RawBake extends Storage {
        @SuppressWarnings("rawtypes")
        @Bake CompletionStage prepare(Cache cache) { return CompletableFuture.completedFuture(null); }
    }

    @Version("1") @RegisterDatabase(key = "bad", side = Side.SERVER)
    private static final class WrongBakeResult extends Storage {
        @Bake CompletionStage<String> prepare(Cache cache) { return CompletableFuture.completedFuture("bad"); }
    }

    @Version("1") @RegisterDatabase(key = "bad", side = Side.SERVER)
    private static final class WrongBakeArgument extends Storage {
        @Bake CompletionStage<Void> prepare(DataObject args) { return CompletableFuture.completedFuture(null); }
    }

    @Version("1") @RegisterDatabase(key = "bad", side = Side.SERVER)
    private static final class Mixed extends Storage {
        @Bake @DataGetter(key = "mixed", side = Side.SERVER)
        DataObject read(DataObject args) { return args; }
    }

    @Version("1") @RegisterFileMethod(parent = CommandSystemFiles.KEY, key = "bad", side = Side.SERVER)
    private static final class BadTemplate extends Files {
        @DataGetter(key = "valid.txt", side = Side.SERVER)
        DataObject valid(Snapshot file) { return initial; }
        @DataGetter(key = "docs/<file.txt", side = Side.SERVER)
        DataObject bad(Snapshot file) { return initial; }
    }

    @Version("1") @RegisterFileMethod(parent = CommandSystemFiles.KEY, key = "bad", side = Side.SERVER)
    private static final class BlankTemplate extends Files {
        @DataGetter(key = "  ", side = Side.SERVER)
        DataObject read(Snapshot file) { return initial; }
    }

    @Version("1") @RegisterDatabase(key = "bad", side = Side.SERVER)
    private static final class NotFileSource extends Storage {
        @DataGetter(key = "file.txt", side = Side.SERVER)
        DataObject read(FileSource.Snapshot file) { return initial; }
    }

    @Version("1") @RegisterFileMethod(parent = CommandSystemFiles.KEY, key = "bad", side = Side.COMMON)
    private static final class ExportProcessor extends Files {
        @DataGetter(key = "file.txt", side = Side.COMMON)
        DataObject read(Snapshot file) { return initial; }
    }

    @Version("1") @RegisterFileMethod(parent = CommandSystemFiles.KEY, key = "bad", side = Side.SERVER)
    private static final class StaticProcessor extends Files {
        @DataGetter(key = "file.txt", side = Side.SERVER)
        static DataObject read(Snapshot file) { throw new AssertionError(); }
    }

    @Version("1") @RegisterFileMethod(parent = CommandSystemFiles.KEY, key = "bad", side = Side.SERVER)
    private static final class AsyncProcessor extends Files {
        @DataGetter(key = "file.txt", side = Side.SERVER)
        CompletionStage<DataObject> read(Snapshot file) { return CompletableFuture.completedFuture(initial); }
    }

    @Version("1") @RegisterFileMethod(parent = CommandSystemFiles.KEY, key = "bad", side = Side.SERVER)
    private static final class WatchProcessor extends Files {
        @DataGetter(key = "file.txt", side = Side.SERVER)
        DataObject read(Snapshot file, DirtyMarkTransfer dirty) { return initial; }
    }

    @Version("1") @RegisterDatabase(key = "bad", side = Side.SERVER)
    private static final class RepeatedParameter extends Storage {
        @DataGetter(key = "<id>/fields/<id>", side = Side.SERVER)
        DataObject read(DataObject args) { return args; }
    }

    @Version("1") @RegisterDatabase(key = "bad", side = Side.SERVER)
    private static final class RepeatedShape extends Storage {
        @DataGetter(key = "<id>/health", side = Side.COMMON)
        DataObject read(DataObject args) { return args; }
        @DataGetter(key = "<name>/health", side = Side.SERVER)
        DataObject other(DataObject args) { return args; }
    }

    @Version("1") @RegisterFileMethod(parent = CommandSystemFiles.KEY, key = "bad", side = Side.SERVER)
    private static final class DuplicateProcessor extends Files {
        @DataGetter(key = "docs/<file>.txt", side = Side.SERVER)
        DataObject file(Snapshot file) { return initial; }
        @DataGetter(key = "docs/<name>.txt", side = Side.SERVER)
        DataObject business(DataObject args) { return args; }
    }

    @Version("1") @RegisterFileMethod(parent = CommandSystemFiles.KEY, key = "bad", side = Side.SERVER)
    private static final class ZeroVersion extends Files {
        @Bake(version = 0) @DataGetter(key = "file.txt", side = Side.SERVER)
        DataObject read(Snapshot file) { return initial; }
    }

    @Version("1") @RegisterDatabase(key = "bad", side = Side.SERVER)
    private static final class NegativeVersion extends Storage {
        @Bake(version = -1)
        CompletionStage<Void> prepare(Cache cache) { return CompletableFuture.completedFuture(null); }
    }

    public static void main(String[] args) throws Exception {
        var bridge = scan(Dist.CLIENT, Remote.class, Local.class, Old.class, ServerOnly.class, UnusedFiles.class);
        var client = new DatabaseRegistryImpl();
        var server = new DatabaseRegistryImpl();
        var thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        var clientLoader = new TrackingLoader(original);
        var serverLoader = new TrackingLoader(original);
        try {
            thread.setContextClassLoader(clientLoader);
            bridge.install(Side.CLIENT, client);
            thread.setContextClassLoader(serverLoader);
            bridge.install(Side.SERVER, server);
        } finally {
            thread.setContextClassLoader(original);
        }
        var empty = DataObjectTypeRegister.builtins().create().builder().build();
        client.init(empty);
        server.init(empty);
        check(created == 0, "扫描、登记和初始化不能提前构造存储");
        check(!client.has("secret", Module.class) && client.supportsWatch("secret:public"), "仅在客户端登记请求桩");
        check(client.supportsWatch("role:watch") && client.supportsWatch("role:asyncWatch"), "代理须采用服务端胜出版本");
        check(server.isCommon("secret:watch") && !client.supportsWatch("secret:watch"), "同名内部键应按所属存储区分");
        check(server.bakeProgress("secret").isEmpty(), "未访问存储不能出现烘焙进度");
        check(server.bakeProgress("files").isEmpty() && client.bakeProgress("files").isEmpty()
                && !server.isCommon("files:docs/index.txt"), "文件处理方法不能提前预热或跨端导出");
        check(server.supportsWatch("files:docs/index.txt") && server.supportsWatch("files:docs/help/index.txt")
                && server.supportsWatch("files:license.txt") && client.supportsWatch("files:preview/index.txt")
                && !client.supportsWatch("files:preview/help/index.txt") && !client.supportsWatch("files:docs/index.txt")
                && !server.supportsWatch("files:preview/index.txt"), "仅在声明端对完整匹配的文件提供监听");
        check(!server.isCommon("role:plain") && server.isCommon("role:async") && server.isCommon("role:watch"), "跨端可见性");
        check(server.isCommon("role:actors/42/health") && client.supportsWatch("role:actors/42/health")
                && !server.isCommon("role:actors/admin/health") && !server.supportsWatch("role:actors/admin/health"),
                "以完整路径选中的方法决定跨端可见性和监听能力");
        unknown(client, "role:plain", empty);
        unknown(server, "role:local", empty);
        unknown(server, "role:removed", empty);
        unknown(server, "plain", empty);
        unknown(client, "role:role:local", empty);
        unknown(client, "files:docs/index.txt", empty);
        unknown(server, "files:preview/index.txt", empty);
        unknown(server, "role:actors/42/health", empty.with("id", "42"));
        unknown(server, "role:actors/42/report.log.txt", empty.with("owner", "other"));
        unknown(server, "role:actors/42/health/more", empty);
        unknown(server, "role:actors/../health", empty);
        unknown(server, "role:actors//health", empty);
        unknown(server, "role:records/.html", empty);
        check(clientLoader.requested.isEmpty() && serverLoader.requested.isEmpty(),
                "登记、初始化、进度查询和无效读取都不应加载实现类");
        check(created == 0, "无效读取不能触发懒加载");
        check(client.read("role:local", empty).toCompletableFuture().join().getBoolean("local"), "客户端胜出类");
        check(client.read("role:inside:local", empty).toCompletableFuture().join().getBoolean("local"), "只在首个冒号处分派");
        int id = server.read("role:plain", empty).toCompletableFuture().join().getInt("id");
        check(created == 2 && server.read("role:async", empty).toCompletableFuture().join().getInt("id") == id,
                "同步和异步函数应复用同一存储");
        check(server.release("role"), "结束读取后应能释放实例");
        check(server.read("role:plain", empty).toCompletableFuture().join().getInt("id") != id, "读取函数不得捕获旧实例");
        var dirty = new DirtyMarkTransfer();
        check(!server.read("role:watch", empty).toCompletableFuture().join().getBoolean("watch"), "普通读取应传 null");
        check(server.read("role:watch", empty, dirty).toCompletableFuture().join().getBoolean("watch"), "同步监听");
        check(server.read("role:asyncWatch", empty, dirty).toCompletableFuture().join().getBoolean("watch"), "异步监听");
        paths(server, empty);
        check(clientLoader.requested.equals(Set.of(Local.class.getName())), "客户端只能解析自己的胜出类");
        check(serverLoader.requested.equals(Set.of(Remote.class.getName())), "服务端只能解析访问过的胜出类");
        for (Class<?> bad : new Class<?>[]{Account.class, AccountWatch.class, Static.class, WrongReturn.class, ExportFile.class,
                Raw.class, WrongSide.class, Duplicate.class, InvalidKey.class, StaticBake.class, RawBake.class,
                WrongBakeResult.class, WrongBakeArgument.class, Mixed.class, BadTemplate.class, BlankTemplate.class,
                NotFileSource.class, ExportProcessor.class, StaticProcessor.class, AsyncProcessor.class,
                WatchProcessor.class, RepeatedParameter.class, RepeatedShape.class, DuplicateProcessor.class,
                ZeroVersion.class, NegativeVersion.class}) {
            var invalid = scan(Dist.DEDICATED_SERVER, bad);
            var invalidLoader = new TrackingLoader(original);
            var table = new DatabaseRegistryImpl();
            try {
                thread.setContextClassLoader(invalidLoader);
                invalid.install(Side.SERVER, table);
                throw new AssertionError("不该接受无效声明 " + bad);
            } catch (IllegalArgumentException expected) {
                check(expected.getMessage().contains(bad.getName()), "失败应保留错误类名");
                check(!table.has("bad", Module.class), "整类校验失败不能残留存储 " + bad);
                check(invalidLoader.requested.isEmpty(), "拒绝无效声明时不应加载实现类 " + bad);
            } finally {
                thread.setContextClassLoader(original);
                table.close();
            }
        }
        try (var table = new DatabaseRegistryImpl()) {
            var conflicting = scan(Dist.CLIENT, ClientPaths.class, ServerPaths.class);
            try {
                conflicting.install(Side.CLIENT, table);
                throw new AssertionError("请求桩和本地方法不能占用同形路径");
            } catch (IllegalArgumentException expected) {
                check(table.supportsWatch("collision:42/health") && !table.supportsWatch("collision:first"),
                        "保留本地路径，冲突的整组请求桩均不发布");
            }
        }
        PackRegistrationCheck.run();
        FileModuleCheck.run();
        RegistrationPathCheck.run();
        System.out.println("DatabaseBridgeCheck passed");
    }

    private static void paths(DatabaseRegistryImpl server, DataObject empty) {
        var args = empty.with("detail", true);
        var health = server.read("role:actors/0042/health", args, new DirtyMarkTransfer()).toCompletableFuture().join();
        check(health.getString("id").equals("0042") && health.getBoolean("detail") && health.getBoolean("watch")
                && args.values().size() == 1, "原业务参数保持不变，路径参数按字符串传入监听方法");
        var admin = server.read("role:actors/admin/health", empty).toCompletableFuture().join();
        check(admin.getBoolean("admin") && admin.values().size() == 1, "固定路径优先且不注入参数");
        var log = server.read("role:actors/admin/app.v1.log.txt", empty).toCompletableFuture().join();
        check(log.getString("owner").equals("admin") && log.getString("log_name").equals("app.v1")
                && log.values().size() == 2, "固定分支未完整命中时回退，优先长后缀并按终点取参数名");
        var text = server.read("role:actors/42/info.txt", empty).toCompletableFuture().join();
        check(text.getString("name").equals("42") && text.getString("kind").equals("info"), "后缀优先于普通参数");
        var field = server.read("role:actors/42/info.TXT", empty).toCompletableFuture().join();
        check(field.getString("who").equals("42") && field.getString("field").equals("info.TXT"), "后缀区分大小写");
        for (var path : new String[]{"records/main.html", "records/a/b/main.html"}) {
            var data = server.read("role:" + path, empty).toCompletableFuture().join();
            check(data.values().size() == 1 && data.getString("name").equals("main"), "递归目录不产生参数");
        }
    }

    private static DatabaseMethodRegister scan(Dist dist, Class<?>... types) throws Exception {
        var bridge = new DatabaseMethodRegister();
        AutoRegistry.scan(VersionRegistrationCheck.read(types), dist, "test",
                Map.of(RegisterDatabase.class.getName(), bridge, RegisterFileMethod.class.getName(), bridge));
        return bridge;
    }

    private static void unknown(DatabaseRegistryImpl table, String key, DataObject args) {
        try {
            table.read(key, args).toCompletableFuture().join();
            throw new AssertionError("不应包含 " + key);
        } catch (CompletionException expected) {
            check(expected.getCause() != null, "失败应保留原因");
        }
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}

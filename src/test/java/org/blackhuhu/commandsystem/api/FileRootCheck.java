package org.blackhuhu.commandsystem.api;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLPaths;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.codec.JavaDataCodec;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.FileModule;
import org.blackhuhu.commandsystem.api.database.FileRoot;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.RegisterFileMethod;
import org.blackhuhu.commandsystem.api.database.RegistrationPath;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemFiles;
import org.blackhuhu.commandsystem.api.database.command_system.FileRegistration;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.sub_system.file_web.FileWeb;
import org.blackhuhu.commandsystem.api.sub_system.file_web.FileWebReader;
import org.blackhuhu.commandsystem.api.sub_system.file_web.ImportWebNode;
import org.blackhuhu.commandsystem.api.sub_system.file_web.WebNodeFactory;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.auto_register.command_system.ProjectBuild;
import org.blackhuhu.commandsystem.auto_register.common.CommonFiles;
import org.blackhuhu.commandsystem.auto_register.components.ComponentsFiles;
import org.blackhuhu.commandsystem.auto_register.control_pack.ControlPackBuild;
import org.blackhuhu.commandsystem.auto_register.control_pack.ControlPackImpl;
import org.blackhuhu.commandsystem.auto_register.file_web.FileWebImpl;
import org.blackhuhu.commandsystem.auto_register.resource.BuiltinImpl;
import org.blackhuhu.commandsystem.auto_register.resource.ResourceImpl;
import org.blackhuhu.commandsystem.auto_register.shared.SharedFiles;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.register_list.DatabaseMethodRegister;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.PackFixtures;
import org.blackhuhu.commandsystem.subsystem.database.file_source.BuildDocumentCheck;
import org.blackhuhu.commandsystem.subsystem.database.file_source.FileDatabase;
import org.blackhuhu.commandsystem.subsystem.database.server.ServerDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.file_web.FileWebRuntime;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.blackhuhu.commandsystem.subsystem.database.FileSystemModule.filesOf;

/** 注册真实文件来源，在临时游戏目录检查授权范围、文件通知和选包代次。 */
public final class FileRootCheck {
    private static final DataObject EMPTY = DataObjectTypeRegister.builtins().create().builder().build();
    private static final String PAGE = "controlPack:pages/main.html";
    private static final String SHARED = "controlPack:shared.txt";

    @Version("1") @RegisterFileMethod(parent = CommandSystemFiles.KEY, key = LocalFiles.KEY, side = Side.COMMON)
    public static final class LocalFiles extends FileDatabase {
        public static final class Layout implements FileRegistration {
            @Override public RegistrationPath directory(RegistrationPath parent) {
                return new RegistrationPath(parent, "panel_files");
            }
        }

        static final String KEY = "testUI";
    }

    public static void main(String[] args) throws Exception {
        Path game = Files.createTempDirectory("file-root-check-");
        try {
            FMLPaths.loadAbsolutePaths(game);
            var bridge = new DatabaseMethodRegister();
            AutoRegistry.scan(VersionRegistrationCheck.read(ProjectBuild.class, ControlPackBuild.class, LocalFiles.class, ControlPackImpl.class,
                            SharedFiles.class, CommonFiles.class, ComponentsFiles.class,
                            ResourceImpl.class, BuiltinImpl.class),
                    Dist.CLIENT, "test", Map.of(RegisterDatabase.class.getName(), bridge, RegisterFileMethod.class.getName(), bridge));
            try (var local = new DatabaseRegistryImpl(); var server = new ServerDatabaseRegistryImpl()) {
                bridge.install(Side.CLIENT, local);
                bridge.install(Side.SERVER, server);
                local.init(EMPTY);
                server.init(EMPTY);
                Path root = game.resolve("config/command_system");
                BuildDocumentCheck.run(root, local, server, EMPTY);
                reject(() -> local.readFile("build:build.json", null));
                Files.writeString(root.resolve("cache/private.txt"), "private");
                Files.writeString(root.resolve("../outside.txt"), "outside");
                Files.writeString(Files.createDirectories(root.resolve("panel_files/ui")).resolve("main.txt"), "old");
                for (String name : new String[]{"A", "B"}) {
                    Path pack = Files.createDirectories(root.resolve("custom").resolve(name).resolve("server"));
                    Files.writeString(Files.createDirectories(pack.resolve("pages")).resolve("main.html"), name);
                    Files.writeString(pack.resolve("shared.txt"), "identical");
                    Files.writeString(pack.resolve(name + ".txt"), name);
                }
                PackFixtures.install(server, root, "A", "B", "bridge");
                ordinaryFiles(local, root);
                independentRoots(local, root);
                pathPreload(server);
                fileWebSwitch(server);
                qualifiedImports(server, root);
                controlPacks(server, root);
            }
        } finally {
            try (var paths = Files.walk(game)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
        System.out.println("FileRootCheck OK");
    }

    private static void ordinaryFiles(DatabaseRegistryImpl db, Path root) throws Exception {
        FileRoot files = db.fileRoot(LocalFiles.KEY);
        check(files.available() && get(files.files()).equals(List.of("ui/main.txt")),
                "普通来源不能枚举缓存目录和控制包");
        try {
            db.fileRoot(PAGE);
            throw new AssertionError("根视图只接受来源注册键");
        } catch (IllegalArgumentException expected) {
            check(!filesOf(db).release(LocalFiles.KEY), "查询和枚举文件根不应创建存储");
        }
        Path file = root.resolve("panel_files/ui/main.txt");
        for (String path : new String[]{"cache/private.txt", "controlpacks/A/pages/main.html",
                "../outside.txt", file.toAbsolutePath().toString()}) {
            reject(() -> db.readFile("testUI:" + path, null));
        }
        for (String invalid : List.of("command_system:panel_files/ui/main.txt", "panel_files:ui/main.txt",
                "ui/main.txt", "testUI:../cache/private.txt", "testUI:panel_files/ui/main.txt", "testUI:../shared/x.txt"))
            reject(() -> db.readFile(invalid, null));
        check(db.has(CommandSystemFiles.KEY, CommandSystemFiles.class) && !db.has(LocalFiles.KEY, FileModule.class) && filesOf(db).has(LocalFiles.KEY, FileModule.class), "文件根必须隶属文件系统");
        try {
            db.fileRoot("command_system");
            throw new AssertionError("不能枚举整个项目");
        } catch (IllegalArgumentException expected) {}
        var stamp = files.stamp();
        var mark = new DirtyMarkTransfer();
        var failed = new DirtyMarkTransfer();
        reject(() -> db.readFile("testUI:ui/missing.txt", failed));
        var before = get(db.readFile("testUI:ui/main.txt", mark));
        Files.writeString(file.resolveSibling("missing.txt"), "now present");
        Files.writeString(file, "updated");
        awaitChange(db, mark);
        check(!failed.isDirty(), "首次读取失败不能留下监听");
        check(text(get(db.readFile("testUI:ui/missing.txt", null))).equals("now present"),
                "缺失文件创建后允许重新读取");
        check(!db.markCleanIfCurrent(mark), "文件已变但尚未交付，不能确认");
        var after = get(db.readFile("testUI:ui/main.txt", mark));
        check(text(before).equals("old") && text(after).equals("updated") && !after.stamp().same(before.stamp())
                && stamp.same(files.stamp()), "内容更新只改变文件戳，保留已交付快照");
        confirm(db, mark);
        db.unwatchFile("testUI:ui/main.txt", mark);
    }

    /** 同名文件只能复用各自来源的缓存。一个根的写入、退订和释放都不影响其他根。 */
    private static void independentRoots(DatabaseRegistryImpl db, Path project) throws Exception {
        String path = "nested/pages/card.txt";
        for (String name : List.of("shared", "common", "components")) {
            Path file = project.resolve(name).resolve(path);
            Files.createDirectories(file.getParent());
            Files.writeString(file, name);
            check(get(db.fileRoot(name).files()).equals(List.of(path)), "目录未相对于所属根枚举 " + name);
        }
        var left = new DirtyMarkTransfer();
        var right = new DirtyMarkTransfer();
        var a = get(db.readFile("shared:" + path, left));
        var b = get(db.readFile("common:" + path, right));
        var components = filesOf(db).get(ComponentsFiles.KEY, FileSource.class).orElseThrow();
        var c = get(components.readFile(path, null));
        check(text(a).equals("shared") && text(b).equals("common") && text(c).equals("components")
                && a.identity() != b.identity() && b.identity() != c.identity()
                && c.identity() == get(db.readFile("components:" + path, null)).identity(),
                "相同内部键必须按来源隔离，模块视图和完整键应共用文件身份");
        reject(() -> db.read("components:" + path, EMPTY));
        var recipe = new Recipe();
        check(get(db.bakeFile("shared:" + path, recipe, null)).equals("baked shared")
                && get(db.bakeFile("common:" + path, recipe, null)).equals("baked common")
                && get(components.bakeFile(path, recipe, null)).equals("baked components")
                && recipe.calls.get() == 3, "烘焙产物跨来源复用");
        Files.writeString(project.resolve("shared").resolve(path), "new shared");
        awaitChange(db, left);
        check(!right.isDirty() && text(get(db.readFile("shared:" + path, left))).equals("new shared"),
                "一个目录变更污染同名文件监听");
        confirm(db, left);
        db.unwatchFile("shared:" + path, left);
        check(filesOf(db).release("shared"), "退订后应该能释放对应来源");
        Files.writeString(project.resolve("common").resolve(path), "new common");
        awaitChange(db, right);
        check(!left.isDirty() && text(get(db.readFile("common:" + path, right))).equals("new common"),
                "释放相邻来源破坏另一个根的监听");
        db.unwatchFile("common:" + path, right);
    }

    private static void pathPreload(ServerDatabaseRegistryImpl server) throws Exception {
        var warmed = new CompletableFuture<String>();
        var calls = new AtomicInteger();
        server.registerFileProcessor("controlPack:pages/<name>.html", true, true, false, 1, "test",
                (instance, file) -> {
                    calls.incrementAndGet();
                    String body = text(file);
                    warmed.complete(body);
                    return EMPTY.with("body", body);
                });
        UUID player = UUID.randomUUID(), account = UUID.randomUUID();
        PackFixtures.connect(server, player);
        server.putAccount(account, EMPTY.with("playerId", player).with("accountId", account)
                .with(ControlPack.ACCOUNT_FIELD, "custom:A"));
        var db = server.forPlayer(player);
        filesOf(db).get(ControlPack.KEY, ControlPack.class).orElseThrow();
        check(get(warmed).equals("A"), "内建文件来源首次就绪时应从当前授权包预热");
        check(get(db.read(PAGE, EMPTY)).getString("body").equals("A") && calls.get() == 1,
                "具体路径与目录预热共用同一份结果");
        db.selectControlPack("custom:B");
        check(get(db.read(PAGE, EMPTY)).getString("body").equals("B") && calls.get() == 2,
                "换包复用路径规则，不能复用原包的同名内容");
    }

    private static void fileWebSwitch(ServerDatabaseRegistryImpl server) throws Exception {
        var html = new WebNodeFactory.WithImports<String>() {
            @Override public Class<String> type() { return String.class; }
            @Override public String parse(String path, byte[] bytes) { return new String(bytes, UTF_8); }
            @Override public List<String> imports(String data) {
                return data.lines().filter(line -> line.startsWith(">")).map(line -> line.substring(1)).toList();
            }
        };
        server.registerDatabaseMethod(FileWeb.KEY, () -> FileWebImpl.class);
        server.attachFileWeb(new FileWebRuntime(suffix -> suffix.equals("html") ? html : null));
        UUID player = UUID.randomUUID(), account = UUID.randomUUID();
        PackFixtures.connect(server, player);
        server.putAccount(account, EMPTY.with("playerId", player).with("accountId", account)
                .with(ControlPack.ACCOUNT_FIELD, "custom:A"));
        var db = server.forPlayer(player);
        var web = db.get(FileWeb.KEY, FileWebReader.class).orElseThrow();
        var dirty = new DirtyMarkTransfer();
        var old = get(web.retainRoot(PAGE, String.class, dirty));
        check(old.read(dirty).data().equals("A") && get(web.retainRoot(PAGE, dirty)) == old,
                "重复持有同一个 A 包入口");

        db.selectControlPack("custom:B");
        check(dirty.isDirty() && !db.markCleanIfCurrent(dirty) && web.getNode(PAGE).isEmpty(),
                "换包后所有旧持有失效，旧图不能用于置净");
        reject(() -> web.read(old, dirty));
        try {
            old.read(dirty);
            throw new AssertionError("旧包节点不能继续交付快照");
        } catch (IllegalStateException | SecurityException expected) {
            // 旧节点可能已被回收，也可能被其他根持有。
        }
        var fresh = get(web.retainRoot(PAGE, String.class, dirty));
        check(fresh != old && fresh.read(dirty).data().equals("B"), "原标记可以重新持有 B 包的同名入口");
        confirm(db, dirty);
        web.releaseRoot(old, dirty);
        check(web.getNode(PAGE).orElseThrow() == fresh && get(web.read(fresh, dirty)).data().equals("B"),
                "迟到的旧入口归还不能撤销新入口");
        web.releaseRoot(fresh, dirty);
    }

    private static void qualifiedImports(ServerDatabaseRegistryImpl server, Path root) throws Exception {
        var player = UUID.randomUUID();
        var account = UUID.randomUUID();
        PackFixtures.connect(server, player);
        server.putAccount(account, EMPTY.with("playerId", player).with("accountId", account)
                .with(ControlPack.ACCOUNT_FIELD, "custom:bridge"));
        var db = server.forPlayer(player);
        var web = db.get(FileWeb.KEY, FileWebReader.class).orElseThrow();
        Path pack = Files.createDirectories(root.resolve("custom/bridge/server"));
        Path shared = Files.createDirectories(root.resolve("shared"));
        Files.writeString(root.resolve("panel_files/shell.html"), ">controlPack:main.html");
        Files.writeString(root.resolve("panel_files/private.html"), "private");
        Files.writeString(shared.resolve("child.html"), ">./leaf.html");
        Files.writeString(shared.resolve("leaf.html"), "shared");
        Files.writeString(root.resolve("common/utils.html"), "common");
        Files.writeString(root.resolve("components/card.html"), ">common:utils.html");
        Files.writeString(shared.resolve("escape.html"), ">../private.html");
        Files.writeString(shared.resolve("indirect.html"), ">testUI:private.html");
        check(text(get(db.readFile("testUI:private.html", null))).equals("private"), "注册的私有来源应该可以直读");
        Files.writeString(pack.resolve("main.html"), ">shared:child.html\n>controlPack:local.html\n>components:card.html");
        Files.writeString(pack.resolve("local.html"), "local");
        var mixed = new DirtyMarkTransfer();
        var independent = new DirtyMarkTransfer();
        var shell = get(web.retainRoot("testUI:shell.html", mixed));
        var sharedNode = get(web.retainRoot("shared:child.html", independent));
        var main = (ImportWebNode<?>) web.getNode("controlPack:main.html").orElseThrow();
        check(main.read(mixed).children().get("shared:child.html") == sharedNode
                && web.getNode("shared:leaf.html").orElseThrow().read(mixed).data().equals("shared")
                && web.getNode("controlPack:local.html").orElseThrow().read(mixed).data().equals("local")
                && web.getNode("common:utils.html").orElseThrow().read(mixed).data().equals("common"),
                "跨来源引用未保留原始键或相对路径未继承目标来源");
        check(db.markCleanIfCurrent(mixed) && db.markCleanIfCurrent(independent), "混合图确认失败");
        Files.writeString(shared.resolve("leaf.html"), "changed");
        awaitChange(server, mixed);
        awaitChange(server, independent);
        get(web.read(shell, mixed));
        confirm(db, mixed);
        check(independent.isDirty(), "一张图不能替其他订阅者确认");
        get(web.read(sharedNode, independent));
        confirm(db, independent);

        var privateMark = new DirtyMarkTransfer();
        var privateNode = get(web.retainRoot("testUI:private.html", privateMark));
        for (var denied : List.of("testUI:private.html", "shared:../private.html", "shared:indirect.html",
                "shared:escape.html", "testUI:controlpacks/B/pages/main.html",
                "testUI:cache/private.html", "controlPack:../B/pages/main.html", "raw:secret.html",
                "resource:commandsystem:private.html", "builtin:commandsystem:controlpacks/other/main.html")) {
            String name = "deny" + Math.abs(denied.hashCode()) + ".html";
            Files.writeString(pack.resolve(name), ">" + denied);
            forbidden(() -> web.retainRoot("controlPack:" + name, new DirtyMarkTransfer()));
        }
        check(privateNode.read(privateMark).data().equals("private"), "拒绝跨根引用不应影响已有的直接读取");
        web.releaseRoot(privateNode, privateMark);
        for (String denied : List.of("resource:demo:controlpacks/other/main.html",
                "builtin:demo:controlpacks/other/main.html", "builtin:demo:controlpacks/shared/../../x.html",
                "resource:demo:/root.html", "resource:demo:../private.html", "resource:demo:dir//file.html",
                "builtin:../private.html", "builtin:C:\\windows\\file.html")) {
            forbidden(() -> db.readFile(denied, null));
        }
        for (String invalid : List.of("resource:demo:shared", "resource:demo:../other",
                "builtin:demo:pack/sub", "builtin::name", "fake:demo:name")) {
            try {
                db.selectControlPack(invalid);
                throw new AssertionError("非法选择仍通过 " + invalid);
            } catch (IllegalArgumentException expected) { }
        }

        db.selectControlPack("custom:B");
        check(mixed.isDirty() && web.getNode("testUI:shell.html").isEmpty(), "普通入口中的旧包依赖没有失效");
        check(!independent.isDirty() && sharedNode.read(independent).data().equals(">./leaf.html"), "切包污染了独立配置图");
        reject(() -> web.read(shell, mixed));
        web.releaseRoot(sharedNode, independent);
        check(web.getNode("shared:leaf.html").isEmpty(), "混合图未完整解除");
    }

    private static void forbidden(Supplier<CompletionStage<?>> action) throws Exception {
        try {
            get(action.get());
            throw new AssertionError("越权读取成功");
        } catch (ExecutionException rejected) {
            check(rejected.getCause() instanceof SecurityException || rejected.getCause() instanceof IllegalArgumentException,
                    "应在触碰实体文件前拒绝读取 " + rejected.getCause());
        } catch (SecurityException | IllegalArgumentException expected) { }
    }

    private static void controlPacks(ServerDatabaseRegistryImpl server, Path root) throws Exception {
        UUID player = UUID.randomUUID(), first = UUID.randomUUID(), second = UUID.randomUUID();
        var account = EMPTY.with("playerId", player).with("accountId", first);
        PackFixtures.connect(server, player);
        server.putAccount(first, account);
        var db = server.forPlayer(player);
        var files = db.fileRoot(ControlPack.KEY);
        var ordinary = db.fileRoot(LocalFiles.KEY);
        var ordinaryStamp = ordinary.stamp();
        var unbound = files.stamp();
        check(!files.available() && get(files.files()).isEmpty(), "未选包时没有可枚举内容");
        reject(() -> db.readFile(PAGE, null));
        reject(() -> db.bakeFile(SHARED, new Recipe(), null));

        var a = account.with(ControlPack.ACCOUNT_FIELD, "custom:A");
        var b = account.with(ControlPack.ACCOUNT_FIELD, "custom:B");
        server.putAccount(first, a);
        var stampA = files.stamp();
        check(!stampA.same(unbound), "首次选包应更新根目录代次");
        checkPack(files, "A");
        for (String path : new String[]{"../B/pages/main.html", "../../ui/main.txt",
                root.resolve("custom/A/server/pages/main.html").toAbsolutePath().toString()}) {
            reject(() -> db.readFile("controlPack:" + path, null));
        }
        var dirty = new DirtyMarkTransfer();
        var firstPage = get(db.readFile(PAGE, dirty));
        check(text(firstPage).equals("A"), "内部键直接定位当前包");
        product(db, 1);
        var started = new CompletableFuture<Void>();
        var resume = new CompletableFuture<Void>();
        var late = db.bakeFile(PAGE, snapshot -> {
            started.complete(null);
            get(resume);
            return text(snapshot);
        }, null);
        try {
            get(started);
            server.putAccount(first, b);
            var stampB = files.stamp();
            check(!stampA.same(stampB) && dirty.isDirty(), "同账号换包应置脏旧监听并更换根代次");
            checkPack(files, "B");
            check(text(get(db.readFile(PAGE, dirty))).equals("B"), "原标记可以在新包中重新登记");
            confirm(db, dirty);
            product(db, 1);
            server.putAccount(first, a);
            check(!files.stamp().same(stampA) && !files.stamp().same(stampB) && dirty.isDirty(),
                    "切回 A 也不能恢复旧的根代次");
        } finally {
            resume.complete(null);
        }
        reject(() -> late);
        checkPack(files, "A");
        var returned = get(db.readFile(PAGE, dirty));
        check(text(returned).equals("A") && returned.identity() != firstPage.identity()
                && ordinaryStamp.same(ordinary.stamp()), "切回 A 后须更换文件身份，普通配置根代次保持不变");
        confirm(db, dirty);
        product(db, 0);

        server.putAccount(second, b.with("accountId", second));
        server.bindAccount(player, second);
        check(dirty.isDirty(), "换号时应先通知旧包监听者，再解除监听");
        try {
            files.available();
            throw new AssertionError("旧账号的根视图不能跟随切号");
        } catch (SecurityException expected) {
            // 新账号须从自己的绑定重新获取根视图。
        }
        reject(() -> db.readFile(PAGE, null));
        var next = server.forPlayer(player);
        checkPack(next.fileRoot(ControlPack.KEY), "B");
        product(next, 1);
        var mark = new DirtyMarkTransfer();
        check(text(get(next.readFile(PAGE, mark))).equals("B"), "第二个账号使用自己的控制包");
        Files.writeString(root.resolve("custom/B/server/pages/main.html"), "B changed");
        awaitChange(server, mark);
        check(text(get(next.readFile(PAGE, mark))).equals("B changed"), "主表轮询应转发至当前账号");
        confirm(next, mark);
        var pack = filesOf(next).get(ControlPack.KEY, ControlPack.class).orElseThrow();
        next.selectControlPack("custom:B");
        check(!mark.isDirty() && pack.currentKey().orElseThrow().equals("custom:B"), "重复选包不中断已有监听");
        next.selectControlPack(null);
        check(mark.isDirty() && pack.currentKey().isEmpty(), "清除选择后原包监听置脏，现有视图同步更新");
        reject(() -> pack.readFile("pages/main.html", mark));
        next.selectControlPack("custom:A");
        check(text(get(pack.readFile("pages/main.html", mark))).equals("A"), "原视图只向新包读取");
        confirm(next, mark);
    }

    private static void checkPack(FileRoot root, String name) throws Exception {
        var files = get(root.files());
        check(root.available() && files.equals(List.of(name + ".txt", "pages/main.html", "rules.lua", "shared.txt")),
                "只返回当前包排序后的相对文件键 " + name);
        try {
            files.removeFirst();
            throw new AssertionError("文件列表应为只读快照");
        } catch (UnsupportedOperationException expected) {
            // 保留来源的只读结果。
        }
    }

    private static void awaitChange(DatabaseRegistryImpl owner, DirtyMarkTransfer dirty) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!dirty.isDirty()) {
            owner.pollFileChanges();
            check(System.nanoTime() < end, "等待真实文件变更通知超时");
            if (!dirty.isDirty()) TimeUnit.MILLISECONDS.sleep(10);
        }
    }

    private static void confirm(DatabaseRegistry db, DirtyMarkTransfer mark) {
        check(mark.isDirty() && db.markCleanIfCurrent(mark) && !mark.isDirty(), "读取后须由调用方确认最新版本");
    }

    private static final class Recipe implements Cache.PersistentBaker<FileSource.Snapshot, String>, JavaDataCodec<String> {
        final AtomicInteger calls = new AtomicInteger();
        @Override public DataType productType() { return new DataType("test:root", 1); }
        @Override public JavaDataCodec<String> codec() { return this; }
        @Override public Class<String> javaType() { return String.class; }
        @Override public byte[] encodeJava(String value) { return value.getBytes(UTF_8); }
        @Override public String decodeJava(byte[] bytes) { return new String(bytes, UTF_8); }
        @Override public String bake(FileSource.Snapshot file) {
            calls.incrementAndGet();
            return "baked " + text(file);
        }
    }

    /** 每次使用新的烘焙器排除内存命中。两个包的输入路径和内容相同。 */
    private static void product(DatabaseRegistry db, int expected) throws Exception {
        var recipe = new Recipe();
        check(get(db.bakeFile(SHARED, recipe, null)).equals("baked identical") && recipe.calls.get() == expected,
                "磁盘成品须按账号和实际包隔离，同包重选应命中");
    }

    private static String text(FileSource.Snapshot file) { return new String(file.bytes(), UTF_8); }

    private static <T> T get(CompletionStage<T> stage) throws Exception {
        return stage.toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    private static void reject(Supplier<CompletionStage<?>> action) throws Exception {
        try {
            get(action.get());
            throw new AssertionError("未授权或过期请求不应成功");
        } catch (ExecutionException failure) {
            check(failure.getCause() instanceof Exception, "拒绝读取应保留原因");
        } catch (SecurityException | IllegalArgumentException | IllegalStateException expected) {
            // 允许在调度前拒绝过期绑定或非法路径。
        }
    }

    private static void check(boolean passed, String message) {
        if (!passed) throw new AssertionError(message);
    }
}

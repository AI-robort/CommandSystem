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
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.register_list.DatabaseMethodRegister;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.file_source.FileDatabase;
import org.blackhuhu.commandsystem.util.Side;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.blackhuhu.commandsystem.subsystem.database.FileSystemModule.filesOf;

/** 在临时游戏目录检查文件来源隔离、文件通知和缓存。 */
public final class FileRootCheck {
    private static final DataObject EMPTY = DataObjectTypeRegister.builtins().create().builder().build();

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
            AutoRegistry.scan(VersionRegistrationCheck.read(LocalFiles.class),
                    Dist.CLIENT, "test", Map.of(RegisterDatabase.class.getName(), bridge, RegisterFileMethod.class.getName(), bridge));
            try (var local = new DatabaseRegistryImpl()) {
                bridge.install(Side.CLIENT, local);
                for (String name : List.of("shared", "common", "components")) {
                    var path = new RegistrationPath(null, name);
                    local.registerDirectory(path);
                    local.registerFileSource(name, () -> LocalFiles.class);
                    local.registerFileRoot(name, path);
                }
                local.init(EMPTY);
                Path root = game.resolve("config/command_system");
                Files.writeString(root.resolve("cache/private.txt"), "private");
                Files.writeString(root.resolve("../outside.txt"), "outside");
                Files.writeString(Files.createDirectories(root.resolve("panel_files/ui")).resolve("main.txt"), "old");
                ordinaryFiles(local, root);
                independentRoots(local, root);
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
                "普通来源只能枚举自身目录");
        try {
            db.fileRoot("testUI:ui/main.txt");
            throw new AssertionError("根视图只接受来源注册键");
        } catch (IllegalArgumentException expected) {
            check(!filesOf(db).release(LocalFiles.KEY), "查询和枚举文件根不应创建存储");
        }
        Path file = root.resolve("panel_files/ui/main.txt");
        for (String path : new String[]{"cache/private.txt", "sibling/pages/main.txt",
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
        var components = filesOf(db).get("components", FileSource.class).orElseThrow();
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

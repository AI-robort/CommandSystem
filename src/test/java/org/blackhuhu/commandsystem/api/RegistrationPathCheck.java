package org.blackhuhu.commandsystem.api;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLPaths;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.FileModule;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.RegisterFileMethod;
import org.blackhuhu.commandsystem.api.database.RegistrationPath;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemFiles;
import org.blackhuhu.commandsystem.api.database.command_system.FileRegistration;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.auto_register.control_pack.ControlPackImpl;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.register_list.DatabaseMethodRegister;
import org.blackhuhu.commandsystem.subsystem.database.DatabasePaths;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.file_source.FileDatabase;
import org.blackhuhu.commandsystem.util.Side;

import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.blackhuhu.commandsystem.subsystem.database.FileSystemModule.filesOf;

/** 真实注解扫描，刻意打乱父子顺序，在临时游戏目录检查目录继承与句柄生命周期。 */
public final class RegistrationPathCheck {
    private static final List<String> calls = new ArrayList<>();
    private static final CompletableFuture<DataObject> gate = new CompletableFuture<>();

    @Version("1") @RegisterFileMethod(parent = CommandSystemFiles.KEY, key = LocalFiles.KEY, side = Side.COMMON)
    public static final class LocalFiles extends FileDatabase {
        public static final class Layout implements FileRegistration {
            @Override public RegistrationPath directory(RegistrationPath parent) {
                return new RegistrationPath(parent, "design") {
                    @Override public java.util.List<RegistrationPath> directories() {
                        return java.util.List.of(
                            new RegistrationPath(this, "icons"),
                            new RegistrationPath(this, "styles"));
                    }
                };
            }
        }

        static final String KEY = "localUI";
    }

    public abstract static class Base implements Module {
        DataObject empty;
        public void init(DataObject data) { empty = data; calls.add("+" + getClass().getSimpleName()); }
        public boolean has(String key, Class<?> type, Class<?>... also) { return false; }
        public <T> Optional<T> get(String key, Class<T> type, Class<?>... also) { return Optional.empty(); }
        public boolean release(String key) { return false; }
        public void saveOnRelease() { calls.add("-" + getClass().getSimpleName()); }
    }

    @Version("1") @RegisterFileMethod(parent = "localUI", key = "ui", side = Side.COMMON)
    public static final class Old extends Base {
        public static final class Layout implements FileRegistration {
            @Override public RegistrationPath directory(RegistrationPath parent) {
                return new RegistrationPath(parent, "obsolete");
            }
        }
    }

    @Version("2") @RegisterFileMethod(parent = "localUI", key = "ui", side = Side.COMMON)
    public static final class Ui extends Base {
        public static final class Layout implements FileRegistration {
            @Override public RegistrationPath directory(RegistrationPath parent) {
                return new RegistrationPath(parent, "panels") {
                    @Override public java.util.List<RegistrationPath> directories() {
                        return java.util.List.of(
                            new RegistrationPath(this, "presets"));
                    }
                };
            }
        }
    }

    @Version("1") @RegisterFileMethod(parent = "localUI:ui", key = "skin", side = Side.COMMON)
    public static final class Skin extends Base {
        public static final class Layout implements FileRegistration {
            @Override public RegistrationPath directory(RegistrationPath parent) {
                return new RegistrationPath(parent, "themes");
            }
        }
    }

    @Version("1") @RegisterFileMethod(parent = "localUI:skin", key = "entry", side = Side.COMMON)
    public static final class Entry extends Base {
        public static final class Layout implements FileRegistration {
            @Override public RegistrationPath directory(RegistrationPath parent) {
                return new RegistrationPath(parent, "blue");
            }
        }

        @DataGetter(key = "<name>.txt", side = Side.CLIENT)
        @Bake(preload = false, persistent = false)
        DataObject file(FileSource.Snapshot source) { return empty.with("content", new String(source.bytes(), UTF_8)); }

        @DataGetter(key = "wait", side = Side.CLIENT)
        CompletionStage<DataObject> waitForRelease(DataObject args) { return gate; }
    }

    @Version("1") @RegisterFileMethod(parent = "localUI:ui", key = "redirect", side = Side.CLIENT)
    public static final class Redirect extends Base {
        public static final class Layout implements FileRegistration {
            @Override public RegistrationPath directory(RegistrationPath parent) {
                return new RegistrationPath(parent, "icons") {
                    @Override public String rootPath() { return "design/shared/"; }
                };
            }
        }

        @DataGetter(key = "mark.txt", side = Side.CLIENT)
        DataObject file(FileSource.Snapshot source) { return empty.with("content", new String(source.bytes(), UTF_8)); }
    }

    @Version("1") @RegisterFileMethod(parent = "controlPack", key = "ui", side = Side.COMMON)
    public static final class PackUi extends Base {
        public static final class Layout implements FileRegistration {
            @Override public RegistrationPath directory(RegistrationPath parent) {
                return new RegistrationPath(parent, "drone_selector");
            }
        }
    }

    @Version("1") @RegisterFileMethod(parent = "controlPack:ui", key = "folder", side = Side.COMMON)
    public static final class Pages extends Base {
        public static final class Layout implements FileRegistration {
            @Override public RegistrationPath directory(RegistrationPath parent) {
                return new RegistrationPath(parent, "pages");
            }
        }
    }

    @Version("1") @RegisterFileMethod(parent = "localUI", key = "bad", side = Side.CLIENT)
    public static final class Invalid extends Base {
        public static final class Layout implements FileRegistration {
            @Override public RegistrationPath directory(RegistrationPath parent) {
                return new RegistrationPath(parent, "escape/sub");
            }
        }
    }

    @Version("1") @RegisterFileMethod(parent = "localUI:unknown", key = "bad", side = Side.CLIENT)
    public static final class Missing extends Base {}

    @Version("1") @RegisterFileMethod(parent = CommandSystemFiles.KEY, key = "bad", side = Side.CLIENT)
    public static final class Reserved extends Base {
        public static final class Layout implements FileRegistration {
            @Override public RegistrationPath directory(RegistrationPath parent) {
                return new RegistrationPath(parent, "custom");
            }
        }
    }

    @Version("1") @RegisterFileMethod(parent = "localUI:b", key = "a", side = Side.CLIENT)
    public static final class A extends Base {}

    @Version("1") @RegisterFileMethod(parent = "localUI:a", key = "b", side = Side.CLIENT)
    public static final class B extends Base {}

    @Version("1") @RegisterFileMethod(parent = "localUI", key = "bad", side = Side.CLIENT)
    public static final class Escape extends Base {
        public static final class Layout implements FileRegistration {
            @Override public RegistrationPath directory(RegistrationPath parent) {
                return new RegistrationPath(parent, "") {
                    @Override public String rootPath() { return "design/../"; }
                };
            }
        }
    }

    @Version("1") @RegisterFileMethod(parent = CommandSystemFiles.KEY, key = "noFolder", side = Side.CLIENT)
    public static final class NoFolder extends FileDatabase {}

    @Version("1") @RegisterFileMethod(parent = CommandSystemFiles.KEY, key = "case", side = Side.CLIENT)
    public static final class Collision extends FileDatabase {
        public static final class Layout implements FileRegistration {
            @Override public RegistrationPath directory(RegistrationPath parent) {
                return new RegistrationPath(parent, "DESIGN");
            }
        }
    }

    @Version("1") @RegisterFileMethod(parent = CommandSystemFiles.KEY, key = "bad", side = Side.CLIENT)
    public static final class InvalidExtra extends Base {
        public static final class Layout implements FileRegistration {
            @Override public RegistrationPath directory(RegistrationPath parent) {
                return new RegistrationPath(parent, "") {
                    @Override public java.util.List<RegistrationPath> directories() {
                        return java.util.List.of(
                            new RegistrationPath(this, "ok"),
                            new RegistrationPath(this, "escape/sub"));
                    }
                };
            }
        }
    }

    @Version("1") @RegisterFileMethod(key = "bad", parent = "absent", side = Side.CLIENT)
    public static final class MissingRoot extends Base {}

    @Version("1") @RegisterFileMethod(key = "bad", parent = "localUI:ui:extra", side = Side.CLIENT)
    public static final class Malformed extends Base {}

    @Version("1") @RegisterFileMethod(key = "bad", parent = "localUI", side = Side.CLIENT)
    public static final class Outside extends Base {
        public static final class Layout implements FileRegistration {
            @Override public RegistrationPath directory(RegistrationPath parent) {
                return new RegistrationPath(parent, "icons") {
                    @Override public String rootPath() { return "other/"; }
                };
            }
        }
    }

    static void run() throws Exception {
        var game = Files.createTempDirectory("registered-directories-");
        try {
            FMLPaths.loadAbsolutePaths(game);
            var root = DatabasePaths.root();
            invalid(Invalid.class);
            invalid(Reserved.class);
            invalid(Missing.class);
            invalid(A.class, B.class);
            invalid(Escape.class);
            invalid(Outside.class);
            invalid(MissingRoot.class);
            invalid(NoFolder.class);
            invalid(InvalidExtra.class);
            invalid(Collision.class);
            try {
                scan(Dist.CLIENT, Malformed.class).directories();
                throw new AssertionError("未拒绝非法 parent");
            } catch (RuntimeException expected) {
                check(expected.getCause() instanceof IllegalArgumentException
                        && expected.getCause().getMessage().contains("localUI:ui:extra"), "异常原因不匹配 " + expected);
            }
            check(Files.notExists(root), "无效声明不能写盘");
            DatabasePaths.initialize(List.of());
            check(Files.isDirectory(root) && Files.notExists(root.resolve("design")), "无注册项时应只准备项目根和缓存");
            var types = new Class<?>[]{Entry.class, Pages.class, Ui.class, Redirect.class, Skin.class, Old.class, PackUi.class};
            var server = scan(Dist.DEDICATED_SERVER, types);
            DatabasePaths.initialize(server.directories());
            check(Files.notExists(root.resolve("design/shared/icons")), "独立服不能创建客户端专用目录");
            var bridge = scan(Dist.CLIENT, types);
            try (var db = new DatabaseRegistryImpl()) {
                bridge.install(Side.CLIENT, db);
                var empty = DataObjectTypeRegister.builtins().create().builder().build();
                db.init(empty);
                for (String path : List.of("custom", "builtin", "design/styles", "design/icons", "design/panels/presets"))
                    check(Files.isDirectory(root.resolve(path)), "未创建额外目录 " + path);
                var file = root.resolve("design/panels/themes/blue/base.txt");
                Files.writeString(file, "leaf");
                Files.writeString(root.resolve("design/shared/icons/mark.txt"), "custom");
                db.init(empty);
                check(calls.isEmpty() && Files.notExists(root.resolve("design/obsolete"))
                        && Files.notExists(root.resolve("design/panels/icons")) && Files.notExists(root.resolve("drone_selector"))
                        && Files.notExists(root.resolve("command_system")), "目录的版本、来源或惰性错误");
                check(bridge.directory(Side.CLIENT, ControlPack.KEY, "folder").directory()
                        .equals("drone_selector/pages/"), "虚拟根未继承");
                check(bridge.directory(Side.CLIENT, LocalFiles.KEY, "entry").directory()
                        .equals("design/panels/themes/blue/"), "下属目录未继承磁盘根");
                String key = "localUI:panels/themes/blue/base.txt";
                check(db.read(key, empty).toCompletableFuture().get(10, TimeUnit.SECONDS)
                                .getString("content").equals("leaf"), "继承目录未用于文件模板");
                check(calls.equals(List.of("+Ui", "+Skin", "+Entry")), "加载顺序 " + calls);
                var ui = filesOf(db).get(LocalFiles.KEY, FileModule.class).orElseThrow();
                var stage = db.read("localUI:wait", empty);
                check(!ui.release("ui"), "异步读取中不能释放上级");
                gate.complete(empty);
                stage.toCompletableFuture().get(10, TimeUnit.SECONDS);
                check(ui.release("ui") && calls.equals(List.of("+Ui", "+Skin", "+Entry", "-Entry", "-Skin", "-Ui")),
                        "释放顺序 " + calls);
                check(db.read("localUI:shared/icons/mark.txt", empty).toCompletableFuture()
                        .get(10, TimeUnit.SECONDS).getString("content").equals("custom"), "重写的根未用于读取");
            }
        } finally {
            try (var paths = Files.walk(game)) {
                for (var file : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
            }
        }
        System.out.println("RegistrationPathCheck OK");
    }

    private static DatabaseMethodRegister scan(Dist side, Class<?>... types) throws Exception {
        var registry = new DatabaseMethodRegister();
        var all = new ArrayList<Class<?>>(List.of(types));
        all.add(LocalFiles.class);
        all.add(ControlPackImpl.class);
        AutoRegistry.scan(VersionRegistrationCheck.read(all.toArray(Class<?>[]::new)), side, "test", Map.of(
                RegisterDatabase.class.getName(), registry, RegisterFileMethod.class.getName(), registry));
        return registry;
    }

    private static void invalid(Class<?>... types) throws Exception {
        var bridge = scan(Dist.CLIENT, types);
        try {
            bridge.directories();
            throw new AssertionError("未拒绝非法目录声明 " + Arrays.toString(types));
        } catch (IllegalArgumentException expected) {}
    }

    private static void check(boolean passed, String message) { if (!passed) throw new AssertionError(message); }
}

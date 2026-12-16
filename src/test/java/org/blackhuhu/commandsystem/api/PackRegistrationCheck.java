package org.blackhuhu.commandsystem.api;

import net.neoforged.api.distmarker.Dist;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.RegisterFileMethod;
import org.blackhuhu.commandsystem.api.database.RegistrationPath;
import org.blackhuhu.commandsystem.api.database.command_system.FileRegistration;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ServerControlPackCatalog.Registration;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.auto_register.control_pack.ControlPackImpl;
import org.blackhuhu.commandsystem.register_list.DatabaseMethodRegister;
import org.blackhuhu.commandsystem.subsystem.database.server.ServerDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** 同一注册声明在两种物理环境下必须生成一致的资格规则。 */
final class PackRegistrationCheck {
    // 仅验证普通文件注册的版本选择和元数据读取，不能给游戏强加固定入口。
    public abstract static class TestModule implements Module {
        @Override public void init(DataObject initial) {}
        @Override public void saveOnRelease() {}
        @Override public boolean has(String key, Class<?> type, Class<?>... also) { return false; }
        @Override public <T> java.util.Optional<T> get(String key, Class<T> type, Class<?>... also) {
            return java.util.Optional.empty();
        }
        @Override public boolean release(String key) { return false; }
    }
    @Version("1")
    @RegisterFileMethod(parent = "controlPack", key = "optional", side = Side.CLIENT)
    public static final class OptionalFile extends TestModule {
        @DataGetter(key = "aux.json", side = Side.CLIENT)
        DataObject get(FileSource.Snapshot file) { throw new AssertionError(); }
    }
    @Version("1")
    @RegisterFileMethod(parent = "controlPack", key = "rules", side = Side.SERVER, required = true)
    public static final class Rules extends TestModule {
        @DataGetter(key = "rules.lua", side = Side.SERVER)
        DataObject get(FileSource.Snapshot file) { throw new AssertionError(); }
    }

    @Version("1")
    @RegisterFileMethod(parent = "controlPack", key = "parent", side = Side.CLIENT)
    public static final class Parent extends TestModule {
        public static final class Layout implements FileRegistration {
            @Override public RegistrationPath directory(RegistrationPath parent) {
                return new RegistrationPath(parent, "ui");
            }
        }
    }

    @Version("1")
    @RegisterFileMethod(parent = "controlPack:parent", key = "child", side = Side.CLIENT)
    public static final class Old extends TestModule {
        @DataGetter(key = "old.html", side = Side.CLIENT)
        DataObject old(FileSource.Snapshot file) { throw new AssertionError(); }
    }

    @Version("2")
    @RegisterFileMethod(parent = "controlPack:parent", key = "child", side = Side.CLIENT, required = true)
    public static final class Page extends TestModule {
        public static final class Layout implements FileRegistration {
            @Override public RegistrationPath directory(RegistrationPath parent) {
                return new RegistrationPath(parent, "pages");
            }
        }

        @DataGetter(key = "main.html", side = Side.CLIENT)
        DataObject page(FileSource.Snapshot file) { throw new AssertionError(); }
        @DataGetter(key = "state", side = Side.CLIENT)
        DataObject state(DataObject args) { throw new AssertionError(); }
    }

    @Version("1")
    @RegisterFileMethod(parent = "controlPack", key = "shared", side = Side.COMMON, required = true)
    public static final class Both extends TestModule {
        @DataGetter(key = "meta.json", side = Side.CLIENT)
        DataObject client(FileSource.Snapshot file) { throw new AssertionError(); }
        @DataGetter(key = "meta.json", side = Side.SERVER)
        DataObject server(FileSource.Snapshot file) { throw new AssertionError(); }
    }

    @Version("1")
    @RegisterFileMethod(parent = "controlPack", key = "bad", side = Side.CLIENT, required = true)
    public static final class Missing extends TestModule {
        @DataGetter(key = "query", side = Side.CLIENT)
        DataObject query(DataObject args) { throw new AssertionError(); }
    }

    private static DatabaseMethodRegister scan(Dist dist, Class<?>... classes) throws Exception {
        var bridge = new DatabaseMethodRegister();
        AutoRegistry.scan(VersionRegistrationCheck.read(classes), dist, "test", Map.of(
                RegisterDatabase.class.getName(), bridge, RegisterFileMethod.class.getName(), bridge));
        return bridge;
    }

    static void run() throws Exception {
        for (var dist : List.of(Dist.CLIENT, Dist.DEDICATED_SERVER)) {
            var bridge = scan(dist, Page.class, Both.class, Old.class, Parent.class,
                    OptionalFile.class, ControlPackImpl.class, Rules.class);
            var thread = Thread.currentThread();
            var parent = thread.getContextClassLoader();
            try (var db = new ServerDatabaseRegistryImpl()) {
                thread.setContextClassLoader(new ClassLoader(parent) {
                    @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                        if (name.equals(Page.class.getName()) || name.equals(OptionalFile.class.getName()))
                            throw new AssertionError("服务端加载了客户端处理类 " + name);
                        return super.loadClass(name, resolve);
                    }
                });
                bridge.install(Side.SERVER, db);
                var entries = bridge.controlPackRegistrations();
                var expected = Set.of(
                        new Registration("child", Side.CLIENT, true, List.of("ui/pages/main.html")),
                        new Registration("optional", Side.CLIENT, false, List.of("aux.json")),
                        new Registration("shared", Side.CLIENT, true, List.of("meta.json")),
                        new Registration("shared", Side.SERVER, true, List.of("meta.json")),
                        new Registration("rules", Side.SERVER, true, List.of("rules.lua")));
                if (!Set.copyOf(entries).equals(expected) || entries.size() != expected.size())
                    throw new AssertionError("错误的控制包资格规则 " + dist + " " + entries);
            } finally { thread.setContextClassLoader(parent); }
        }
        var invalid = scan(Dist.DEDICATED_SERVER, ControlPackImpl.class, Missing.class);
        try {
            invalid.controlPackRegistrations();
            throw new AssertionError("必需项不能只有普通查询");
        } catch (IllegalArgumentException expected) {
            if (!expected.getMessage().contains("bad") || !expected.getMessage().contains("CLIENT")) throw expected;
        }
        System.out.println("PackRegistrationCheck OK: dedicated/client metadata, hierarchy, versions, COMMON");
    }
}

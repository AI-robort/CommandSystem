package org.blackhuhu.commandsystem.api;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.IoSupplier;
import net.neoforged.neoforge.resource.EmptyPackResources;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.neoforged.api.distmarker.Dist;
import org.blackhuhu.commandsystem.api.database.annotation.RegisterDefaultFile;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.subsystem.file_save.Config;
import org.blackhuhu.commandsystem.api.subsystem.file_save.ConfigWriter;
import org.blackhuhu.commandsystem.api.subsystem.file_save.RegisterFileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDatabase;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.event.FileWatchEvents;
import org.blackhuhu.commandsystem.event.TestFileServices;
import org.blackhuhu.commandsystem.database.file.CommandSystemFiles;
import org.blackhuhu.commandsystem.database.file.DefaultBuild;
import org.blackhuhu.commandsystem.database.registry.DefaultFiles;
import org.blackhuhu.commandsystem.register_list.FileCodecRegister;
import org.blackhuhu.commandsystem.subsystem.control_pack.ControlPack;
import org.blackhuhu.commandsystem.subsystem.file_reader_write.JsonFileReader;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.file_reader_write.DataFileReaderImpl;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.stream.Stream;

/** 通过本端管理器启动真实注册表。只有资源包和配置目录由测试提供。 */
public final class DefaultFileCheck {
    private static final String ROOT = "commandsystem:defaults/build.json";
    private static final String PACK = "demo:control_pack/sample/build.json";
    static DataFileReaderImpl readers(Side side) {
        var files = new DataFileReaderImpl(FileWatchEvents.watcher(side));
        FileCodecRegister.install(files);
        return files;
    }

    static class Base implements DataStorage {
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
    }

    @Version("1") @RegisterDatabase("root_file")
    static class Parent extends Base implements Config {
        int calls;
        @Override public void create(ConfigWriter writer) { calls++; }
    }

    @Version("1") @RegisterFileModule(value = "child", side = Side.SERVER)
    static class Old extends Base implements FileModule, Config {
        @Override public Optional<File> resolve(String path) { return Optional.empty(); }
        @Override public void create(ConfigWriter writer) { throw new AssertionError("落选版本被调用"); }
    }

    static class Inherited extends Old {
        int calls;
        int initialized;
        ConfigWriter expired;
        @Override public void init(DataObject shared) { initialized++; }
        @Override public void create(ConfigWriter writer) {
            check(writer.side() == Side.SERVER && initialized == 1, "初始化或逻辑端错误");
            calls++;
            expired = writer;
            writer.build("settings", ResourceLocation.parse("demo:extra/build.json"));
        }
    }

    @Version("2") @RegisterFileModule(value = "child", side = Side.SERVER)
    static class Winner extends Inherited {
        int extra;
        @Override @RegisterDefaultFile public void create(ConfigWriter writer) { super.create(writer); }
        @RegisterDefaultFile private void another(ConfigWriter writer) {
            writer.build("second", ResourceLocation.parse("demo:extra/build.json"));
            extra++;
        }
    }

    static class Unused extends Old {
        Unused() { throw new AssertionError("无声明类型的工厂不应启动"); }
    }

    static class ReadOnly extends Base {
        ReadOnly() { throw new AssertionError("不应初始化没有构建入口的类"); }
    }

    static class Failure extends Base implements Config {
        @Override public void create(ConfigWriter writer) { throw new IllegalStateException("expected config failure"); }
    }

    static class AnnotationOnly extends Base {
        int calls;
        boolean crossThreadRejected;
        @RegisterDefaultFile private void prepare(ConfigWriter writer) {
            check(writer.side() == Side.SERVER, "手动注册串端");
            // 共享线程池中的 join 可能由本线程直接执行任务，显式使用新的虚拟线程。
            crossThreadRejected = CompletableFuture.supplyAsync(
                    () -> rejected(writer), Thread::startVirtualThread).join();
            calls++;
        }
    }

    public static void main(String[] args) throws Exception {
        var rules = RegistryScan.rules();
        RegistryScan.scan(VersionRegistrationCheck.read(JsonFileReader.class, DefaultBuild.class,
                DefaultBuild.ResourceHandle.class, CommandSystemFiles.class, Parent.class,
                ControlPack.class, Old.class, Winner.class), Dist.CLIENT, "defaults", rules);
        RegistryScan.registerMembers(rules, Dist.CLIENT);
        var services = new TestFileServices();
        ClientManager.Lifecycle.start();
        ServerAccountManager.Lifecycle.start();
        try {
            var server = ServerAccountManager.getInstance().getRegistry();
            var client = ClientManager.getInstance().getRegistry();
            check(server.storages().containsKey(List.of("build")) && !server.fileRegistry().has("build")
                    && server.fileRegistry().has("child") && !client.fileRegistry().has("child"), "分端注册路径错误");
            server.registerStorage("lazy", ReadOnly.class);
            server.registerFactory("factory", Unused::new);
            server.fileRegistry().register("inherited", Inherited.class);
            checkFiles(Files.createTempDirectory("commandsystem-defaults-"));
            concurrent(Files.createTempDirectory("commandsystem-dual-"));
            check(server.get("build").toCompletableFuture().join() != client.get("build").toCompletableFuture().join(),
                    "两端共用了 build 实例");
        } finally {
            ServerAccountManager.Lifecycle.stop();
            ClientManager.Lifecycle.stop();
            services.close();
        }
        System.out.println("DefaultFileCheck passed: dispatch, lifetime, boundaries, preservation, retry, concurrent sides");
    }

    private static void checkFiles(Path config) throws Exception {
        var files = readers(Side.SERVER);
        var server = ServerAccountManager.getInstance().getRegistry();
        var assets = new Assets();
        String manifest = """
                {"directories":["empty","../escape","cache/bad","custom/bad","builtin/bad","alias/escape"],
                 "copy":{"ui/page.html":"resource:demo:page","ui/style.css":"resource:demo:style",
                         "build.json":"resource:demo:page",
                         "alias/leak":"resource:demo:page",
                         "broken":"resource:demo:broken","../leak":"resource:demo:page",
                         "missing":"resource:demo:absent","C:/escape":"resource:demo:page"}}
                """;
        assets.put(ROOT, "{\"server\":" + manifest + "}");
        assets.put("demo:page", "页面\r\n");
        assets.put("demo:style", "body {}");
        assets.put("demo:extra/build.json", "{\"directories\":[\"extra\"]}");
        String pack = """
                {"packinfo":{"id":"demo:sample","version":"1.0","uuid":"1739b289-85c6-45b7-9c67-b2b047924cf6"},
                 "copy":{"leak.html":"resource:demo:page","../leak":"resource:demo:page"}}
                """;
        assets.put(PACK, pack);
        assets.put("demo:control_pack/sample/ui/page.html", "内置页面\r\n");
        assets.put("demo:control_pack/sample/nested/build.json", pack.replace("\"copy\":", "\"copyToLocal\":false,\"copy\":"));
        assets.put("demo:control_pack/sample/nested/secret.txt", "nested");
        assets.put("other:control_pack/sample/build.json", pack.replace("\"copy\":", "\"copyToLocal\":false,\"copy\":"));
        assets.items.put(ResourceLocation.parse("demo:broken"), new Resource(null, () -> new InputStream() {
            int n;
            @Override public int read() throws IOException {
                if (++n > 3) throw new IOException("expected interrupted resource");
                return 123;
            }
        }));

        Path root = config.resolve("command_system");
        linkOutside(Files.createDirectories(root));
        var custom = Files.createDirectories(root.resolve("custom/demo_sample"));
        Files.writeString(custom.resolve("build.json"), pack);
        Files.writeString(custom.resolve("page.html"), "manual");
        var builtin = root.resolve("builtin/demo_sample");
        DefaultFiles.prepare(server, Side.SERVER, config, files, assets);
        var parent = (Parent) server.storages().get(List.of("root_file")).get();
        var child = (Winner) server.storages().get(List.of("root_file", "child")).get();
        var inherited = (Inherited) server.storages().get(List.of("root_file", "inherited")).get();
        check(parent.calls == 1 && child.calls == 1 && child.extra == 1 && inherited.calls == 1,
                "父项、子项或独立下属方法重复或遗漏");
        check(rejected(child.expired), "过期写入头仍可使用");
        check(Files.notExists(root.resolve("build.json")) && Files.isDirectory(root.resolve("empty"))
                && Files.isDirectory(root.resolve("settings/extra")) && Files.isDirectory(root.resolve("second/extra"))
                && assets.reads("demo:extra/build.json") == 1, "根模板或其他模块的清单未生效，或重复读取同一模板");
        check(Files.readString(builtin.resolve("ui/page.html")).equals("内置页面\r\n")
                && Files.readString(builtin.resolve("build.json")).equals(pack) && assets.reads(PACK) == 1
                && !Files.exists(builtin.resolve("leak.html")) && !Files.exists(builtin.resolve("nested"))
                && !Files.exists(root.resolve("builtin/other_sample")) && !Files.exists(root.resolve("builtin/bad")),
                "内置包未按目录独立导出或执行了旧 copy");
        check(Files.readString(custom.resolve("page.html")).equals("manual") && !Files.exists(custom.resolve("leak.html"))
                && !Files.exists(custom.resolve("ui")), "custom 执行了旧 copy 或被自动补文件");
        check(!Files.exists(config.resolve("leak")) && !Files.exists(config.resolve("escape"))
                && !Files.exists(config.resolve("outside/escape")) && !Files.exists(config.resolve("outside/leak"))
                && !Files.exists(root.resolve("cache")) && !Files.exists(root.resolve("custom/bad"))
                && !Files.exists(root.resolve("custom/leak")) && !Files.exists(root.resolve("broken"))
                && !Files.exists(root.resolve("missing")), "默认文件写入越界或半成品");
        try (var paths = Files.walk(root)) {
            check(paths.noneMatch(path -> path.toString().endsWith(".tmp")), "写入失败残留临时文件");
        }
        Path page = root.resolve("ui/page.html");
        Path style = root.resolve("ui/style.css");
        check(Files.readString(page).equals("页面\r\n"), "原始字节改变");
        Files.writeString(page, "edited");
        Files.delete(style);
        Files.writeString(builtin.resolve("build.json"), "{");
        Files.delete(builtin.resolve("ui/page.html"));
        assets.put("demo:broken", "recovered");
        String local = "{\"directories\":[\"ignored\"]}";
        Files.writeString(root.resolve("build.json"), local);
        assets.put(ROOT, "{\"server\":" + manifest.replace("\"empty\"", "\"moved\"") + "}");
        DefaultFiles.prepare(server, Side.SERVER, config, files, assets);
        check(Files.readString(page).equals("edited") && Files.readString(style).equals("body {}")
                && Files.readString(root.resolve("broken")).equals("recovered") && Files.isDirectory(root.resolve("moved"))
                && Files.notExists(root.resolve("ignored")) && Files.readString(root.resolve("build.json")).equals(local),
                "重载应只使用资源根清单，保留旧文件和已编辑内容");
        check(Files.readString(builtin.resolve("build.json")).equals("{")
                && Files.readString(builtin.resolve("ui/page.html")).equals("内置页面\r\n")
                && Files.notExists(custom.resolve("leak.html")), "磁盘副本影响内置包导出");
        check(assets.reads(ROOT) == 1 && assets.reads("demo:page") == 1 && child.calls == 2
                && child.initialized == 1 && parent.calls == 2 && inherited.calls == 2, "重复打开已有目标或未复用实例");

        server.registerStorage("failure", Failure.class);
        server.registerStorage("annotation", AnnotationOnly.class);
        Files.writeString(root.resolve("build.json"), "{");
        DefaultFiles.prepare(server, Side.SERVER, config, files, assets);
        var annotation = (AnnotationOnly) server.storages().get(List.of("annotation")).get();
        check(Files.readString(root.resolve("build.json")).equals("{") && annotation.calls == 1,
                "损坏清单被覆盖或一项错误中断了后续分发");
        check(annotation.crossThreadRejected, "跨线程仍能写入");
    }

    static void linkOutside(Path root) throws Exception {
        var outside = Files.createDirectory(root.resolveSibling("outside"));
        var alias = root.resolve("alias");
        try {
            Files.createSymbolicLink(alias, outside);
        } catch (FileSystemException denied) {
            if (File.separatorChar != '\\') throw denied;
            // Windows 未开启开发者模式时用目录联接。两端都在新建的测试目录内。
            var process = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden",
                    "-Command", "New-Item -ItemType Junction -Path alias -Target (Resolve-Path -LiteralPath ../outside).Path -ErrorAction Stop")
                    .directory(root.toFile()).redirectErrorStream(true).start();
            if (process.waitFor() != 0) throw new AssertionError(new String(process.getInputStream().readAllBytes()), denied);
        }
        check(Files.isSameFile(alias, outside), "未创建测试链接");
    }

    private static void concurrent(Path config) throws Exception {
        var a = new Assets();
        var b = new Assets();
        String manifest = "{\"copy\":{\"shared\":\"resource:demo:shared\"}}";
        String shared = "{\"client\":" + manifest + ",\"server\":" + manifest + "}";
        a.put(ROOT, shared);
        b.put(ROOT, shared);
        a.put("demo:shared", "client");
        b.put("demo:shared", "server");
        b.put("demo:extra/build.json", "{}");
        var first = CompletableFuture.runAsync(() -> DefaultFiles.prepare(
                ClientManager.getInstance().getRegistry(), Side.CLIENT, config, readers(Side.CLIENT), a));
        var second = CompletableFuture.runAsync(() -> DefaultFiles.prepare(
                ServerAccountManager.getInstance().getRegistry(), Side.SERVER, config, readers(Side.SERVER), b));
        CompletableFuture.allOf(first, second).join();
        var annotation = (AnnotationOnly) ServerAccountManager.getInstance().getRegistry()
                .storages().get(List.of("annotation")).get();
        check(annotation.calls == 2 && annotation.crossThreadRejected, "并发回调未完成跨线程验证");
        check(Set.of("server", "client").contains(Files.readString(config.resolve("command_system/shared"))),
                "同目录并发写入产生了不完整的文件");
    }

    private static boolean rejected(ConfigWriter writer) {
        try {
            writer.build("late", null);
            return false;
        } catch (IllegalStateException expected) {
            return true;
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    static final class Assets implements ResourceManager {
        final Map<ResourceLocation, Resource> items = new LinkedHashMap<>();
        final Map<ResourceLocation, Resource> clientResources = new LinkedHashMap<>();
        final Map<String, AtomicInteger> reads = new LinkedHashMap<>();

        void put(String name, String content) {
            put(items, name, content);
        }

        void putClient(String name, String content) {
            put(clientResources, name, content);
        }

        private void put(Map<ResourceLocation, Resource> target, String name, String content) {
            var count = new AtomicInteger();
            reads.put(name, count);
            target.put(ResourceLocation.parse(name), new Resource(null, () -> {
                count.incrementAndGet();
                return new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8));
            }));
        }

        int reads(String name) { return reads.get(name).get(); }
        @Override public Optional<Resource> getResource(ResourceLocation id) { return Optional.ofNullable(items.get(id)); }
        @Override public Map<ResourceLocation, Resource> listResources(String folder, Predicate<ResourceLocation> filter) {
            var results = new LinkedHashMap<ResourceLocation, Resource>();
            items.forEach((id, resource) -> {
                if (id.getPath().startsWith(folder + "/") && filter.test(id)) results.put(id, resource);
            });
            return results;
        }
        @Override public List<Resource> getResourceStack(ResourceLocation id) { throw new AssertionError(); }
        @Override public Map<ResourceLocation, List<Resource>> listResourceStacks(String folder, Predicate<ResourceLocation> filter) { throw new AssertionError(); }
        @Override public Set<String> getNamespaces() { throw new AssertionError(); }
        @Override public Stream<PackResources> listPacks() {
            return Stream.of(new EmptyPackResources(null, null) {
                @Override public Set<String> getNamespaces(PackType type) {
                    if (type != PackType.CLIENT_RESOURCES) return Set.of();
                    return clientResources.keySet().stream().map(ResourceLocation::getNamespace)
                            .collect(java.util.stream.Collectors.toSet());
                }
                @Override public void listResources(PackType type, String namespace, String folder, ResourceOutput output) {
                    if (type != PackType.CLIENT_RESOURCES) return;
                    clientResources.forEach((id, resource) -> {
                        if (id.getNamespace().equals(namespace) && id.getPath().startsWith(folder + "/"))
                            output.accept(id, resource::open);
                    });
                }
                @Override public IoSupplier<InputStream> getResource(PackType type, ResourceLocation location) {
                    var resource = clientResources.getOrDefault(location, items.get(location));
                    return type == PackType.CLIENT_RESOURCES && resource != null ? resource::open : null;
                }
            });
        }
    }
}

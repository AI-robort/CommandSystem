package org.blackhuhu.commandsystem.api;

import net.neoforged.api.distmarker.Dist;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCache.Key;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheType;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheType.Definition;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemDataRegistry;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemDataRegistry.Registration;
import org.blackhuhu.commandsystem.api.database.command_system.RegisterCommandSystemData;
import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackRegistry.MethodInfo;
import org.blackhuhu.commandsystem.api.database.file_web.WebNodeFactory;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.auto_register.command_system.JsonFileFactory;
import org.blackhuhu.commandsystem.auto_register.control_pack.ManifestBaker;
import org.blackhuhu.commandsystem.register_list.CommandSystemDataMethodRegister;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.database.cache.ResourceCacheRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.command_system.CommandSystemDataRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.control_pack.ControlPackRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.file_web.FileWebImpl;
import org.blackhuhu.commandsystem.subsystem.database.file_web.FileWebRuntime;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.blackhuhu.commandsystem.util.Side.CLIENT;
import static org.blackhuhu.commandsystem.util.Side.SERVER;

/** 通过真实 FML 注解扫描、两端声明和文件网热更新检查统一读取的登记边界。 */
public final class CommandSystemDataRegistrationCheck {
    private static final Key THEME = new Key("theme", "main");
    private static int instances;

    @Version("1.9") @RegisterCommandSystemData(key = "ui")
    private static final class Base implements Registration {
        @Override public void register(CommandSystemDataRegistry data) {
            instances++;
            data.registerFile("ui.theme", "server.json");
        }
    }

    @Version("1.10") @RegisterCommandSystemData(key = "ui", side = CLIENT)
    private static final class Client implements Registration {
        @Override public void register(CommandSystemDataRegistry data) {
            instances++;
            data.registerCache("ui.theme", THEME);
            data.registerFile("ui.theme", "ui/theme.json");
            data.registerCacheType("icons", "icon");
            data.registerCache("portrait", new Key("icon", "main"));
        }
    }

    @Version("1") @RegisterCommandSystemData(key = "wrong", side = CLIENT)
    private static final class Wrong {}

    private static final class Theme implements ResourceCacheType {
        @Override public Definition definition() { return new Definition("theme", 1); }
        @Override public Entry submit(String path, SourceFiles files) { throw new AssertionError("装配期提交了文件"); }
        @Override public void bake(Entry entry, Inputs inputs, OutputStream out) { throw new AssertionError("装配期烘焙"); }
    }

    public static void main(String[] args) throws Exception {
        var codec = DataObjectTypeRegister.builtins().create();
        var json = new JsonFileFactory(codec);
        Function<String, WebNodeFactory<?>> factories = suffix -> "json".equals(suffix) ? json : null;
        var bridge = new CommandSystemDataMethodRegister();
        AutoRegistry.scan(VersionRegistrationCheck.read(Base.class, Client.class), Dist.CLIENT, "mod",
                Map.of(RegisterCommandSystemData.class.getName(), bridge));
        check(instances == 0, "扫描期调用了登记方法");
        Path root = Files.createTempDirectory("command-system-registration").toRealPath();
        try (var server = new ResourceCacheRegistryImpl(SERVER, root, codec);
             var client = new ResourceCacheRegistryImpl(CLIENT, root, codec)) {
            var packs = new ControlPackRegistryImpl(CLIENT);
            packs.registerMethod(new MethodInfo("manifest", "1", "mod"), ManifestBaker::new);
            packs.freeze();
            var serverPacks = new ControlPackRegistryImpl(SERVER);
            serverPacks.freeze();
            server.freeze();
            var theme = new Theme();
            client.senderPort(CLIENT, "mod", "1", true).registerSender(Pattern.compile("theme"), theme);
            client.receiverPort(CLIENT, "mod", "1").registerReceiver(theme.definition(), String.class, (k, s) -> null);
            client.receiverPort(SERVER, "mod", "1").registerReceiver(new Definition("icon", 1), String.class, (k, s) -> null);
            client.freeze();
            var local = bridge.create(CLIENT, packs, client, factories);
            var other = bridge.create(SERVER, serverPacks, server, factories);
            var route = local.route("ui.theme");
            check(THEME.equals(route.fixed()) && route.path().equals("ui/theme.json") && route.reader().from() == CLIENT,
                    "本地缓存未绑定文件");
            check(local.route("icons").type().equals("icon") && local.route("icons").fixed() == null &&
                    local.route("portrait").reader().from() == SERVER && local.route("portrait").path() == null,
                    "多实例和单实例缓存混淆");
            check(instances == 2 && other.route("ui.theme").path().equals("server.json") && other.route("icons") == null
                    && local.route("manifest") == null, "端别、选版或控制包键错误");
            expect(IllegalStateException.class, () -> local.register("late", port -> {}));
            var dedicated = new CommandSystemDataMethodRegister();
            AutoRegistry.scan(VersionRegistrationCheck.read(Wrong.class), Dist.DEDICATED_SERVER, "mod",
                    Map.of(RegisterCommandSystemData.class.getName(), dedicated));
            dedicated.create(CLIENT, packs, client, factories);
            AutoRegistry.scan(VersionRegistrationCheck.read(Wrong.class), Dist.CLIENT, "mod",
                    Map.of(RegisterCommandSystemData.class.getName(), dedicated));
            expect(IllegalArgumentException.class, () -> dedicated.create(CLIENT, packs, client, factories));
            var port = new AtomicReference<CommandSystemDataRegistry>();
            var registry = new CommandSystemDataRegistryImpl();
            registry.register("first", entry -> {
                port.set(entry);
                entry.registerFile("name", "name.json");
            });
            expect(IllegalStateException.class, () -> port.get().registerFile("late", "late.json"));
            registry.register("second", entry -> entry.registerCache("name", THEME));
            expect(IllegalArgumentException.class, () -> registry.freeze(packs, client, factories));
            expect(IllegalStateException.class, () -> registry.route("name"));
            for (Registration invalid : List.<Registration>of(
                    entry -> entry.registerFile("manifest", "a.json"),
                    entry -> entry.registerFile("a", "a.unknown"),
                    entry -> entry.registerCacheType("a", "unknown"),
                    entry -> { entry.registerFile("a", "a.json"); entry.registerFile("a", "b.json"); },
                    entry -> { entry.registerFile("a", "a.json"); entry.registerCacheType("a", "theme"); },
                    entry -> { entry.registerFile("a", "a.json"); entry.registerCache("a", new Key("icon", "main")); })) {
                expect(IllegalArgumentException.class, () -> {
                    var conflict = new CommandSystemDataRegistryImpl();
                    conflict.register("group", invalid);
                    conflict.freeze(packs, client, factories);
                });
            }
            for (String path : List.of("CACHE/a.json", "builtin/a.json", "custom/p/a.json", "x.zip/a.json",
                    "xx:a.json", "../a.json", "/root.json", "a\\b.json", "a//b.json", "a/./b.json", "@/ui.json")) {
                expect(IllegalArgumentException.class, () -> new CommandSystemDataRegistryImpl().register("group",
                        entry -> entry.registerFile("a", path)));
            }
            try (var files = Files.list(root)) { check(files.findAny().isEmpty(), "注册期间创建了文件"); }
            json(root, factories, json);
        } finally {
            try (var files = Files.walk(root)) {
                for (Path path : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
        System.out.println("CommandSystemDataRegistrationCheck passed");
    }

    private static void json(Path root, Function<String, WebNodeFactory<?>> factories, JsonFileFactory json) throws Exception {
        for (String bad : List.of("[]", "{\"x\":1,\"x\":2}", "{}{}", "{\"x\":1e800}")) {
            expect(IOException.class, () -> json.parse("bad.json", bad.getBytes(UTF_8)));
        }
        expect(IOException.class, () -> json.parse("bad.json", new byte[]{(byte) 0xff}));
        var file = root.resolve("menu.json");
        String body = "{\"ui.theme\":\"建筑\",\"nested\":{\"items\":[{\"x\":2},null]}}";
        Files.writeString(file, body);
        try (var runtime = new FileWebRuntime(root, () -> null, factories)) {
            var files = new FileWebImpl();
            files.bind(runtime);
            var node = files.retainRoot("menu.json", DataObject.class);
            var dirty = new DirtyMarkTransfer();
            var original = node.read(dirty).data();
            check(original.getString("ui\\.theme").equals("建筑") && original.getList("nested.items").size() == 2,
                    "原始字段名或列表丢失");
            Files.writeString(file, "  " + body);
            node.retryReload();
            check(!dirty.isDirty() && node.read().data() == original, "相同嵌套内容触发无效重载");
            Files.writeString(file, "{");
            expect(IOException.class, node::retryReload);
            check(!dirty.isDirty() && node.read().data() == original, "无效输入覆盖了成功快照");
            Files.writeString(file, body.replace("2", "3"));
            node.retryReload();
            check(dirty.isDirty() && node.read().data() != original, "内容改变未通知");
            files.releaseRoot(node);
        }
    }

    @FunctionalInterface private interface Action { void run() throws Exception; }

    private static void expect(Class<? extends Exception> type, Action action) throws Exception {
        try { action.run(); }
        catch (Exception failure) {
            if (type.isInstance(failure)) return;
            throw failure;
        }
        throw new AssertionError("缺少预期异常 " + type.getSimpleName());
    }

    private static void check(boolean ok, String reason) { if (!ok) throw new AssertionError(reason); }
}

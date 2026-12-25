package org.blackhuhu.commandsystem.api;

import net.neoforged.api.distmarker.Dist;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.database.file.CommandSystemFiles;
import org.blackhuhu.commandsystem.database.file.DefaultBuild;
import org.blackhuhu.commandsystem.database.file.GetBuildHandle;
import org.blackhuhu.commandsystem.database.file.GuiSettingFiles;
import org.blackhuhu.commandsystem.database.file_web.FileWebStorage;
import org.blackhuhu.commandsystem.database.registry.DefaultFiles;
import org.blackhuhu.commandsystem.event.TestFileServices;
import org.blackhuhu.commandsystem.subsystem.DataBase.GestureHandle;
import org.blackhuhu.commandsystem.subsystem.DataBase.GestureStorage;
import org.blackhuhu.commandsystem.subsystem.file_reader_write.JsonFileReader;
import org.blackhuhu.commandsystem.subsystem.file_web.JsonWebParser;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

/** 只通过注册句柄查询。文件修改、资源重载和连接切换由隔离的运行环境模拟。 */
public final class GestureCheck {
    private static final String HANDLE = "commandsystem:gestures";
    private static final String FILE = "custom_gui_setting/operation.json";
    private static final String CUSTOM = """
            {"bindings":[
              {"trigger":"F","type":"press","gesture":"plain"},
              {"trigger":"F","type":"press","down":["Ctrl"],"gesture":"First.Match"},
              {"trigger":"F","type":"press","up":["Alt"],"gesture":"Second.Match"},
              {"trigger":"F","type":"press","down":["Shift","Ctrl"],"up":["G"],"gesture":"More"},
              {"trigger":"F","type":"release","gesture":"end"},
              {"trigger":"Shift","type":"press","gesture":"any.shift"},
              {"trigger":"LeftShift","type":"press","down":["F"],"gesture":"left.shift.F"},
              {"trigger":"T","down":["Ctrl"],"up":["LeftCtrl"],"gesture":"right.ctrl.only"},
              {"trigger":"action.primary","type":"hold","gesture":"custom.key"}
            ]}
            """;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static DataObject object(Map<String, ?> fields) {
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(fields);
    }

    private static DataHandle apply(String mode, String key) {
        var handle = ClientManager.getInstance().call(HANDLE, object(Map.of(mode, key)));
        check(handle.getBridges().keySet().equals(Set.of("resolve")), "应只授予 resolve " + key);
        return handle;
    }

    private static void expect(DataHandle handle, Map<String, ?> input, String key) {
        var result = handle.get("resolve", object(input)).toCompletableFuture().orTimeout(8, TimeUnit.SECONDS).join();
        String field = result.get("errorCode").isPresent() ? "errorCode" : "gesture";
        String actual = result.get(field).orElseThrow().toJava(String.class);
        check(key.equals(actual) && result.values().size() == 1, input + " -> " + actual + " 预期 " + key);
    }

    private static boolean dirty(DataHandle handle) {
        return handle.getBridges().get("resolve").getDirtyMark().getAsBoolean();
    }

    private static void waitDirty(DataHandle handle) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (!dirty(handle)) {
            check(System.nanoTime() < deadline, "操作表变化未通知解析桥");
            Thread.sleep(20);
        }
    }

    private static String resource(String name) throws IOException {
        try (var input = GestureCheck.class.getResourceAsStream("/assets/commandsystem/defaults/" + name)) {
            if (input == null) throw new IOException("缺少默认资源 " + name);
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    public static void main(String[] args) throws Exception {
        var rules = RegistryScan.rules();
        RegistryScan.scan(VersionRegistrationCheck.read(JsonFileReader.class, JsonWebParser.class,
                DefaultBuild.class, DefaultBuild.ResourceHandle.class, CommandSystemFiles.class, CommandSystemFiles.Handle.class,
                GuiSettingFiles.class, GetBuildHandle.class, FileWebStorage.class, FileWebStorage.Handle.class,
                GestureStorage.class, GestureHandle.class), Dist.CLIENT, "gestures", rules);
        RegistryScan.registerMembers(rules, Dist.CLIENT);
        var services = new TestFileServices();
        ClientManager.Lifecycle.start();
        ServerAccountManager.Lifecycle.start();
        try {
            verify(Files.createTempDirectory("gesture-check-"));
        } finally {
            ServerAccountManager.Lifecycle.stop();
            ClientManager.Lifecycle.stop();
            services.close();
        }
        System.out.println("GestureCheck passed: local handle, independent sources, priority, hot reload, invalidation");
    }

    private static void verify(Path config) throws Exception {
        var client = ClientManager.getInstance();
        var assets = new DefaultFileCheck.Assets();
        for (String path : List.of("build.json", "selector/gui.json", "selector/operation.json",
                "selector/packs.html", "selector/packs.css", "custom_gui/gui_file.json"))
            assets.put("commandsystem:defaults/" + path, resource(path));
        assets.put("commandsystem:defaults/build.json", resource("build.json").replace("\"client\": {", """
                "client": {
                    "resource_keys": "resource:demo:keys/entry.json",
                    "restricted": "command_system:custom_gui_setting/restricted.json",
                """));
        assets.put("demo:keys/entry.json", "{\"keybindings\":\"custom.json\"}");
        assets.put("demo:keys/custom.json", CUSTOM);
        var root = config.resolve("command_system");
        var file = root.resolve(FILE);
        var reads = new AtomicInteger();
        var files = DefaultFileCheck.readers(Side.CLIENT);
        files.registerReader("json", new DataFileReader.ResourceReader() {
            private final JsonFileReader json = new JsonFileReader();
            @Override public DataObject read(Path path) throws IOException {
                if (file.equals(path)) reads.incrementAndGet();
                return json.read(path);
            }
            @Override public DataObject readResource(byte[] bytes) throws IOException { return json.readResource(bytes); }
        });
        DefaultFiles.prepare(client.getRegistry(), Side.CLIENT, config, files, assets);
        check(Files.readString(file).equals(resource("selector/operation.json")), "未复制默认操作表");
        var request = object(Map.of("build", "selector"));
        check(ServerAccountManager.getInstance().call(new CallIdentity.SystemIdentity() {}, HANDLE, request)
                .getBridges().isEmpty(), "服务端注册了手势");
        check(ServerAccountManager.Lifecycle.remote(UUID.randomUUID()).getHandle(HANDLE, request)
                .getBridges().isEmpty(), "允许远端申请手势");
        for (String path : List.of("build.json", "../operation.json", "custom/private/a.json", "cache/probe.json",
                "C:/operation.json", "ctrl:other.json", "folder/a.lua", "/operation.json"))
            check(client.call(HANDLE, object(Map.of("path", path))).getBridges().isEmpty(), "接受非法路径 " + path);
        check(client.call(HANDLE, object(Map.of("path", FILE, "build", "selector"))).getBridges().isEmpty(),
                "允许同时指定两种来源");
        var selector = apply("build", "selector");
        var direct = apply("path", FILE);
        var resource = apply("build", "resource_keys");
        expect(resource, Map.of("trigger", "F", "type", "release"), "end");
        expect(apply("path", "resource:demo:keys/custom.json"), Map.of("keys", "Ctrl+F", "type", "press"), "First.Match");
        Files.writeString(file.resolveSibling("restricted.json"), "{\"keybindings\":\"../custom/private.json\"}");
        expect(apply("build", "restricted"), Map.of("keys", "F"), "INVALID_PATH");
        var malformed = List.of(
                "{\"bindings\":[{\"gesture\":\"x\",\"trigger\":\"F\",\"down\":[\"Ctrl\"],\"up\":[\"Control\"]}]}",
                "{\"bindings\":[{\"gesture\":\"x\",\"trigger\":\"F\",\"down\":[\"F\"]}]}",
                "{\"bindings\":[{\"gesture\":\"x\",\"trigger\":\"F\",\"unknown\":1}]}",
                "{\"bindings\":[{\"gesture\":\" \",\"trigger\":\"F\"}]}",
                "{\"bindings\":[{\"gesture\":\"x\",\"trigger\":\"Ctrl+F\"}]}",
                "{\"bindings\":{},\"A\":\"open\"}");
        for (int i = 0; i < malformed.size(); i++) {
            String name = "malformed-" + i + ".json";
            Files.writeString(root.resolve(name), malformed.get(i));
            expect(apply("path", name), Map.of("keys", "F"), "INVALID_BINDINGS");
        }
        int baseline = reads.get();
        var clicks = IntStream.range(0, 24).mapToObj(i -> CompletableFuture.runAsync(
                () -> expect(i % 2 == 0 ? selector : direct, Map.of("keys", "MouseLeft"), "onclick"),
                Thread::startVirtualThread)).toArray(CompletableFuture[]::new);
        CompletableFuture.allOf(clicks).get(12, TimeUnit.SECONDS);
        check(reads.get() == baseline + 1, "同一操作文件并发重复打开 " + reads);
        expect(selector, Map.of("keys", " mouseLeft + SHIFT "), "onInspect");
        expect(selector, Map.of("keys", List.of("key.keyboard.right.shift"), "trigger", "key.mouse.left"), "onInspect");
        expect(selector, Map.of("trigger", "MouseLeft", "type", "DOUBLE"), "onDoubleClick");
        expect(selector, Map.of("trigger", "MouseLeft", "type", "drag"), "onDrag");
        expect(selector, Map.of("trigger", "MouseLeft", "type", "long"), "onLongPress");
        expect(selector, Map.of("trigger", "MouseRight"), "onContext");
        expect(selector, Map.of("trigger", "Wheel", "type", "scroll"), "onScroll");
        expect(selector, Map.of("keys", "key.keyboard.left.control+key.keyboard.f"), "onSearch");
        expect(selector, Map.of("keys", "unbound"), "NO_GESTURE");
        expect(selector, Map.of("keys", "F++Ctrl"), "INVALID_KEYS");
        expect(selector, Map.of("keys", List.of("F", 2L)), "INVALID_KEYS");
        expect(selector, Map.of(), "INVALID_KEYS");
        expect(selector, Map.of("keys", "Ctrl+F", "path", FILE), "INVALID_KEYS");
        expect(selector, Map.of("keys", "Ctrl+F"), "onSearch");
        check(reads.get() == baseline + 1 && !dirty(selector) && !dirty(direct), "解析重复读取或未置净");
        var other = root.resolve("other.json");
        Files.writeString(other, CUSTOM);
        var independent = apply("path", "other.json");
        expect(independent, Map.of("keys", "Ctrl+F", "type", "press"), "First.Match");
        expect(independent, Map.of("keys", "Alt+F", "type", "press"), "plain");
        expect(independent, Map.of("keys", "F", "type", "press"), "Second.Match");
        expect(independent, Map.of("keys", "Shift+Control+F", "type", "press"), "More");
        expect(independent, Map.of("keys", "Ctrl+Shift+G", "trigger", "F", "type", "press"), "First.Match");
        expect(independent, Map.of("trigger", "F", "type", "release"), "end");
        expect(independent, Map.of("trigger", "action.primary", "type", "hold"), "custom.key");
        expect(independent, Map.of("trigger", "key.keyboard.left.shift", "type", "press"), "any.shift");
        expect(independent, Map.of("trigger", "LeftShift", "type", "press", "keys", "F"), "left.shift.F");
        expect(independent, Map.of("trigger", "RightShift", "type", "press", "keys", "F"), "any.shift");
        expect(independent, Map.of("keys", "T+key.keyboard.right.control"), "right.ctrl.only");
        expect(independent, Map.of("keys", "F+G"), "INVALID_KEYS");
        expect(independent, Map.of("trigger", "F", "type", "release"), "end");
        Files.writeString(file, "{\"Ctrl+F\":\"MiXeD\",\"Z\":\"back\"}");
        waitDirty(selector);
        waitDirty(direct);
        check(!dirty(independent), "无关的操作表被置脏");
        expect(selector, Map.of("keys", "F+ctrl+f"), "MiXeD");
        expect(selector, Map.of("keys", "key.keyboard.left.control+F"), "MiXeD");
        check(!dirty(selector) && dirty(direct), "同源不同句柄共用了置净状态");
        expect(direct, Map.of("keys", "Z", "type", "press"), "NO_GESTURE");
        expect(direct, Map.of("keys", "Z", "type", "release"), "NO_GESTURE");
        expect(direct, Map.of("keys", "Z"), "back");
        Files.writeString(file, "{\"Ctrl+F\":\"one\",\"F+CTRL\":\"bad\"}");
        waitDirty(selector);
        waitDirty(direct);
        expect(selector, Map.of("keys", "F+ctrl"), "MiXeD");
        expect(direct, Map.of("keys", "Z"), "back");
        check(!dirty(selector) && !dirty(direct), "规则回退后未等待新的文件通知");
        expect(apply("path", FILE), Map.of("keys", "F"), "INVALID_BINDINGS");
        Files.writeString(file, "{");
        waitDirty(selector);
        waitDirty(direct);
        expect(selector, Map.of("keys", "F+ctrl"), "MiXeD");
        expect(direct, Map.of("keys", "Z"), "back");
        check(!dirty(selector) && !dirty(direct), "损坏文件重试未正确绑定修复通知");
        Files.writeString(file, "{\"Ctrl+F\":\"Repaired\"}");
        waitDirty(selector);
        waitDirty(direct);
        expect(selector, Map.of("keys", "ctrl+f"), "Repaired");
        expect(direct, Map.of("keys", "F+ctrl"), "Repaired");
        check(!dirty(selector), "修复后仍为脏");
        var entry = root.resolve("custom_gui_setting/gui.json");
        Files.writeString(entry, "{\"keybindings\":\"other.json\"}");
        Files.copy(other, entry.resolveSibling("other.json"));
        waitDirty(selector);
        check(!dirty(direct), "入口变化污染直读句柄");
        expect(selector, Map.of("trigger", "F", "type", "release"), "end");
        Files.writeString(file, "{\"Z\":\"replaced\"}");
        waitDirty(direct);
        check(!dirty(selector) && !dirty(resource), "切换来源后旧文件仍通知解析桥");
        assets.put("demo:keys/custom.json", "{\"F\":\"new.resource\"}");
        DefaultFiles.prepare(client.getRegistry(), Side.CLIENT, config, files, assets);
        ClientManager.Lifecycle.resourcesChanged();
        waitDirty(resource);
        expect(resource, Map.of("keys", "F"), "new.resource");
        check(Files.readString(file).contains("replaced") && Files.readString(entry).contains("other.json"), "覆盖用户配置");
        expect(apply("build", "absent"), Map.of("keys", "F"), "KEY_NOT_FOUND");
        ClientManager.Lifecycle.bind(null);
        expect(selector, Map.of("keys", "F"), "REAPPLY");
    }
}

package org.blackhuhu.commandsystem.database;

import net.minecraft.SharedConstants;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.PackRepository;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;

/** 只使用本端真实签发的句柄。外部编辑只改本轮独立目录。 */
final class BuildHandleScenario {
    private static final Path ROOT = Path.of("config/command_system");
    private final BiFunction<String, DataObject, DataHandle> issue;
    private final boolean client;
    private final DataHandle root, result, lua, summary;
    private final FileWebScenario web;
    private final BuildKeyScenario keys;
    private final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
    private CompletableFuture<?> work;
    private int phase;

    BuildHandleScenario(BiFunction<String, DataObject, DataHandle> issue, boolean client) {
        this.issue = issue;
        this.client = client;
        web = new FileWebScenario(issue, client);
        keys = new BuildKeyScenario(issue, client);
        root = file("command_system", "build.json");
        result = issue.apply("test:build-result", null);
        lua = file("command_system", "shared/test.lua");
        summary = issue.apply("test:summary", null);
        check(ok(summary), "没有签发成品读取句柄");
        check(ok(result), "没有签发默认文件和烘焙结果句柄");
    }

    private DataHandle file(String key, String path) {
        DataHandle handle = issue.apply(key, request(path));
        check(ok(handle), "没有签发 " + key + " " + path);
        return handle;
    }

    private static boolean ok(DataHandle h) {
        return "200".equals(h.key().orElseThrow()) && h.getBridges().keySet().equals(Set.of("read"));
    }

    private static boolean dirty(DataHandle h) {
        return h.getBridges().get("read").getDirtyMark().getAsBoolean();
    }

    private static DataObject request(Object path) {
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("request", path));
    }

    private static DataObject object(DataObject data, String key) {
        return data.get(key).orElseThrow(() -> new AssertionError("没有字段 " + key + " " + data.values().keySet()))
                .toJava(DataObject.class);
    }

    private static String text(DataObject data, String key) {
        return data.get(key).orElseThrow(() -> new AssertionError("没有字符串 " + key + " " + data.values().keySet()))
                .toJava(String.class);
    }

    private static void error(DataObject data, String code) {
        check(code.equals(text(data, "errorCode")), "期望 " + code + "，实际 " + text(data, "errorCode"));
    }

    private static void check(boolean valid, String message) { if (!valid) throw new AssertionError(message); }

    private void manifest(DataObject data, boolean reloaded) {
        String ref = reloaded ? "test:build-request:" + overlayPath()
                : "resource:commandsystem:control_pack/starter/" + (client ? "ui/main.json" : "definitions/tech.json");
        check(text(data, "starter").equals(ref), "没有读到本端的 starter " + text(data, "starter"));
        check(data.get("client").isEmpty() && data.get("server").isEmpty()
                        && data.get("only_server").isPresent() == (reloaded && !client),
                "清单泄漏了另一端配置");
        if (client) check(text(data, "selector").equals(reloaded
                ? "command_system:key-check/moved.json" : "command_system:custom_gui_setting/gui.json"), "选择页引用错误");
        else check(data.get("selector").isEmpty(), "服务端能读取客户端选择页配置");
    }

    private static void packaged(DataObject value, String path) {
        check(path.equals(text(value, "request")) && value.get("system").orElseThrow().toJava(Boolean.class),
                "句柄收到的路径或身份错误");
    }

    private void verify(DataObject answer, boolean reloaded) {
        manifest(object(answer, "build"), reloaded);
        manifest(object(answer, "scanned"), reloaded);
        check(answer.get("round").orElseThrow().toJava(Long.class) == (reloaded ? 2 : 1), "资源重载次数错误");
        for (String entry : Set.of("config", "baked")) {
            var data = object(answer, entry);
            if (reloaded) packaged(data, overlayPath());
            else check((client ? "初始控制包" : "基础科技").equals(text(data, "title")), entry + " 同名键内容错误");
        }
        packaged(object(answer, "request"), "example:scripts/menu.lua");
        var selector = object(answer, "selector");
        if (!client) error(selector, "KEY_NOT_FOUND");
        else if (reloaded) check("moved".equals(text(selector, "value")), "get 未跟随清单的新路径");
        else check(text(object(selector, "import"), "main").equals("packs.html"), "默认回调早于公共文件");
        error(object(answer, "missing"), "KEY_NOT_FOUND");
        error(object(answer, "invalid"), "INVALID_REFERENCE");
        error(object(answer, "empty"), "INVALID_REFERENCE");
        error(object(answer, "unknown"), "UNKNOWN_HANDLE");
    }

    private CompletionStage<Void> readFiles(boolean reloaded) {
        return root.get("read", null).thenCompose(data -> {
            manifest(data, reloaded);
            data.put("starter", "mutated");
            return file("resource", "commandsystem:defaults/build.json").get("read", null);
        }).thenCompose(data -> {
            manifest(data, reloaded);
            return root.get("read", request("shared/test.lua"));
        }).thenCompose(data -> {
            error(data, "INVALID_INPUT");
            return file("command_system", "shared/missing.json").get("read", null);
        }).thenCompose(data -> {
            error(data, "FILE_NOT_FOUND");
            if (!client) return CompletableFuture.<Void>completedStage(null);
            return file("command_system", "custom_gui_setting/gui.json").get("read", null).thenCompose(gui -> {
                if (reloaded) check("edited".equals(text(gui, "value")), "重载覆盖用户修改");
                else check(text(object(gui, "import"), "main").equals("packs.html"), "选择页 JSON 内容错误");
                return file("command_system", "custom_gui_setting/packs.css").get("read", null);
            }).thenAccept(css -> check(text(css, "content").contains("#selector"), "选择页 CSS 未复制或未补缺"));
        });
    }

    private CompletionStage<Void> summary(String expected, long writes) {
        return summary.get("read", null).thenAccept(answer -> {
            check(text(answer, "content").equals(expected)
                    && answer.get("writes").orElseThrow().toJava(Long.class) == writes, "成品内容或生成次数错误");
            check(!dirty(summary) && !dirty(result), "读取成品污染了本次结果或同一存储中的其他桥");
        });
    }

    boolean tick() throws IOException {
        check(System.nanoTime() < deadline, "文件句柄验证超时 " + phase);
        if (!web.tick() || !keys.tick()) return false;
        if (work != null) {
            if (!work.isDone()) return false;
            work.join();
            work = null;
        }
        switch (phase) {
            case 0 -> {
                for (var path : new Object[]{123, "", "../other.json", "C:/other.json", "/other.json", "x\\other.json",
                        "cache/secret.json", "custom/secret.json", "builtin/secret.json", "BUILD.JSON", "build.json/x"}) {
                    check(!ok(issue.apply("command_system", request(path))), "错误路径被授权 " + path);
                }
                check(!ok(issue.apply("resource", request("commandsystem:../private.json"))), "越界资源被授权");
                work = readFiles(false).thenCompose(nothing -> lua.get("read", null))
                        .thenAccept(data -> {
                            check(text(data, "content").equals("return 'before'") && !dirty(lua), "Lua 原文初次读取失败");
                            check(Files.notExists(ROOT.resolve("cache").resolve(client ? "client" : "server").resolve("summary.txt")),
                                    "普通读取或启动扫描触发了未登记的生成函数");
                        }).thenCompose(nothing -> summary("RETURN 'BEFORE'", 1))
                        .thenCompose(nothing -> summary("RETURN 'BEFORE'", 1)).toCompletableFuture();
                phase = 1;
            }
            case 1, 5 -> {
                boolean reload = phase == 5;
                work = result.get("read", null).thenAccept(answer -> {
                    if (answer.get("round").isEmpty() || reload && answer.get("round").orElseThrow().toJava(Long.class) == 1)
                        return;
                    verify(answer, reload);
                    phase = reload ? 6 : 2;
                }).toCompletableFuture();
            }
            case 2 -> {
                Files.writeString(ROOT.resolve("shared/test.lua"), "return 'after'");
                phase = 3;
            }
            case 3 -> {
                if (!dirty(lua) || !dirty(summary)) return false;
                work = lua.get("read", null).thenAccept(data ->
                        check(text(data, "content").equals("return 'after'") && !dirty(lua), "Lua 修改或置净失败"))
                        .thenCompose(nothing -> summary("RETURN 'AFTER'", 2))
                        .toCompletableFuture();
                phase = 4;
            }
            case 4, 6 -> { return true; }
            default -> throw new AssertionError(phase);
        }
        return false;
    }

    private String overlayPath() { return client ? "overlay:client.lua" : "overlay:server.lua"; }

    boolean reloaded() { return phase == 6; }

    void revoked() { web.revoked(); keys.revoked(); }

    void secondPlayer(BiFunction<String, DataObject, DataHandle> player) { web.secondPlayer(player); }

    CompletableFuture<Void> disconnectDuringLoad(Runnable disconnect, Executor server) throws IOException {
        return web.disconnectDuringLoad(disconnect, server);
    }

    /** 模拟外部添加同一份双端清单，再由游戏重载。独立服的测试包也只在 assets 下放一份。 */
    void installPack(PackRepository packs, Path directory) throws IOException {
        keys.installFiles();
        if (client) {
            Files.writeString(ROOT.resolve("custom_gui_setting/gui.json"), "{\"value\":\"edited\"}");
            Files.delete(ROOT.resolve("custom_gui_setting/packs.css"));
        }
        Path pack = directory.resolve("BuildReaderTest").toAbsolutePath().normalize();
        check(pack.startsWith(Path.of("").toAbsolutePath()), "需要独立的测试目录");
        var defaults = Files.createDirectories(pack.resolve("assets/commandsystem/defaults"));
        int format = SharedConstants.getCurrentVersion().getPackVersion(client ? PackType.CLIENT_RESOURCES : PackType.SERVER_DATA);
        Files.writeString(pack.resolve("pack.mcmeta"), """
                {"pack":{"pack_format":%d,"description":"Build reader test"}}
                """.formatted(format));
        Files.writeString(defaults.resolve("build.json"), """
                {
                  "client": {
                    "starter":"test:build-request:overlay:client.lua",
                    "selector":"command_system:key-check/moved.json",
                    "graph":"command_system:key-check/main.json",
                      "html_entry":"command_system:web-check/index.html",
                    "plain":"command_system:key-check/note.plainfile",
                    "broken":"command_system:key-check/broken.json",
                    "malformed":"no-separator",
                    "unknown":"unknown_file_source:note.plainfile",
                    "copy":{
                      "custom_gui_setting/gui.json":"resource:commandsystem:defaults/selector/gui.json",
                      "custom_gui_setting/packs.css":"resource:commandsystem:defaults/selector/packs.css",
                      "build.json":"resource:commandsystem:defaults/selector/gui.json"
                    }
                  },
                  "server":{
                    "only_server":"test:build-request:secret",
                    "starter":"test:build-request:overlay:server.lua",
                    "graph":"command_system:key-check/main.json",
                    "html_entry":"command_system:web-check/index.html",
                    "plain":"command_system:key-check/note.plainfile",
                    "broken":"command_system:key-check/broken.json",
                    "malformed":"no-separator",
                    "unknown":"unknown_file_source:note.plainfile"
                  }
                }
                """);
        var nested = pack.resolve(client ? "assets" : "data").resolve("commandsystem/control_pack/examples");
        var red = Files.createDirectories(nested.resolve("red"));
        var blue = Files.createDirectories(nested.resolve("blue"));
        for (var folder : List.of(red, blue)) {
            Files.writeString(folder.resolve("build.json"), """
                    {"packinfo":{"id":"test:%s","uuid":"%s","version":"1"},"copyToLocal":false}
                    """.formatted(folder.getFileName(), java.util.UUID.randomUUID()));
        }
        Files.writeString(red.resolve("escape.json"), """
                {"import":{"escape":"../blue/shared.lua"}}
                """);
        Files.writeString(blue.resolve("shared.lua"), "return 12");
        Files.writeString(blue.resolve("memory.webprobe"), "from resource");
        Files.writeString(blue.resolve("legacy.diskonly"), "requires disk");
        Files.writeString(Files.createDirectories(blue.resolve("scripts")).resolve("main.lua"),
                "import ../shared.lua as lib");
        packs.reload();
        check(packs.addPack("file/BuildReaderTest"), "未加载隔离游戏的覆盖包");
    }

    void afterReload() {
        web.afterReload();
        keys.afterReload();
        check(dirty(root) && dirty(result), "资源重载未通知清单和烘焙结果句柄");
        work = readFiles(true).toCompletableFuture();
        phase = 5;
    }
}

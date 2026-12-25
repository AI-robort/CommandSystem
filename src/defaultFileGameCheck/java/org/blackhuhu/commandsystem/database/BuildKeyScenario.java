package org.blackhuhu.commandsystem.database;

import org.blackhuhu.commandsystem.api.subsystem.html.file.FileRoot;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebImport;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;

/** 只用正式的清单句柄签发与读取，磁盘写入仅模拟玩家修改。 */
final class BuildKeyScenario {
    private static final Path DIR = Path.of("config/command_system/key-check");
    private final BiFunction<String, DataObject, DataHandle> issue;
    private final boolean client;
    private final DataHandle starter, wrongSide;
    private DataHandle graph, plain, selector, oldSource, gestures;
    private FileWebImport original, oldGraph;
    private CompletableFuture<Void> work;
    private int step;

    BuildKeyScenario(BiFunction<String, DataObject, DataHandle> issue, boolean client) {
        this.issue = issue;
        this.client = client;
        starter = open("starter");
        wrongSide = open(client ? "only_server" : "selector");
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError("get_build " + message);
    }

    private DataHandle open(String key) {
        var input = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("key", key));
        var handle = issue.apply("get_build", input);
        check("200".equals(handle.key().orElseThrow()) && handle.getBridges().keySet().equals(Set.of("read")),
                "未签发只读入口 " + key);
        input.put("key", "replaced");
        return handle;
    }

    private static boolean dirty(DataHandle handle) {
        return handle.getBridges().get("read").getDirtyMark().getAsBoolean();
    }

    private static DataObject read(DataHandle handle) {
        return handle.get("read", null).toCompletableFuture().orTimeout(10, TimeUnit.SECONDS).join();
    }

    private static String text(DataObject data, String key) {
        return data.get(key).orElseThrow(() -> new AssertionError("缺少 " + key + " " + data.values().keySet()))
                .toJava(String.class);
    }

    private static FileWebImport node(DataHandle handle) {
        var data = read(handle);
        if (data.get("errorCode").isPresent()) throw new AssertionError("get_build " + text(data, "errorCode"));
        return data.get("root").orElseThrow().toJava(FileWebImport.class);
    }

    private static void error(DataHandle handle, String expected) {
        var data = read(handle);
        check(expected.equals(text(data, "errorCode")) && data.get("root").isEmpty(), "应返回 " + expected);
    }

    private void initial() {
        var unselected = issue.apply("get_control_build", null);
        var feature = issue.apply("get_control_build", new org.blackhuhu.commandsystem.util.data_object.DataObject(
                Map.of("key", client ? "gui" : "tech_pack")));
        check(unselected.getBridges().keySet().equals(Set.of("read")) && feature.getBridges().keySet().equals(Set.of("read"))
                && read(unselected).values().isEmpty() && read(feature).values().isEmpty(),
                "未选包的账号不能自动使用内置包或根清单");
        check(issue.apply("get_control_build", new org.blackhuhu.commandsystem.util.data_object.DataObject(
                Map.of("key", "gui", "side", "client"))).getBridges().isEmpty(), "控制包句柄允许指定分区");
        original = node(starter);
        check(text(original.data(), "title").equals(client ? "初始控制包" : "基础科技"), "starter 串端");
        check(original.getNickname("main").isPresent() == client, "文件网别名错误");
        check(!dirty(starter), "初次读取为脏");
        error(wrongSide, "KEY_NOT_FOUND");
        error(open("server.starter"), "KEY_NOT_FOUND");
        error(open("client.starter"), "KEY_NOT_FOUND");
        error(open("directories"), "INVALID_REFERENCE");
        gestures = issue.apply("commandsystem:gestures", new org.blackhuhu.commandsystem.util.data_object.DataObject(
                Map.of("build", "selector")));
        check(gestures.getBridges().keySet().equals(client ? Set.of("resolve") : Set.of()), "手势句柄端别或授权错误");
        if (client) {
            selector = open("selector");
            var root = node(selector);
            var main = (FileRoot) root.getNickname("main").orElseThrow();
            check(main.getStyles().getFirst().origin() == main.children().getFirst()
                    && main.getStyles().getFirst().origin().path().equals("packs.css")
                    && main.getRoots().getFirst().children().size() == 2, "选择页缺少样式或模板");
            check("operation.json".equals(text(root.data(), "keybindings")), "未传递选择器的操作表入口");
            check("onInspect".equals(text(resolve(), "gesture")), "默认操作表未按 Shift 区分点击");
            var mark = gestures.getBridges().get("resolve").getDirtyMark();
            check(!mark.getAsBoolean(), "初次解析后仍为脏");
            try {
                Files.writeString(DIR.resolveSibling("custom_gui_setting/operation.json"), "{\"MouseLeft+Shift\":\"updated.key\"}");
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
                while (!mark.getAsBoolean()) {
                    check(System.nanoTime() < deadline, "操作表修改未置脏");
                    Thread.sleep(20);
                }
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError(interrupted);
            }
            check("updated.key".equals(text(resolve(), "gesture")) && !mark.getAsBoolean() && !dirty(selector),
                    "改绑没有生效或影响了页面文件网");
        }
        var injected = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("key", "starter", "side", "server"));
        check(issue.apply("get_build", injected).getBridges().isEmpty(), "允许指定端别");
        check(issue.apply("get_build", null).getBridges().isEmpty(), "允许缺失 key");
        var invalid = starter.get("read", injected).toCompletableFuture().join();
        check(text(invalid, "errorCode").equals("INVALID_INPUT"), "允许调用时换键");
    }

    private DataObject resolve() {
        return gestures.get("resolve", new org.blackhuhu.commandsystem.util.data_object.DataObject(
                Map.of("keys", "Shift+MouseLeft"))).toCompletableFuture().orTimeout(10, TimeUnit.SECONDS).join();
    }

    void installFiles() throws IOException {
        Files.createDirectories(DIR);
        Files.writeString(DIR.resolve("main.json"), "{\"import\":{\"child\":\"lib.lua\"}}");
        Files.writeString(DIR.resolve("lib.lua"), "return 1");
        Files.writeString(DIR.resolve("note.plainfile"), "raw-1");
        Files.writeString(DIR.resolve("broken.json"), "{\"import\":\"missing.lua\"}");
        if (client) Files.writeString(DIR.resolve("moved.json"), "{\"value\":\"moved\"}");
    }

    void afterReload() {
        check(step == 1 && dirty(starter), "根清单重载没有置脏");
        work = CompletableFuture.runAsync(() -> {
            var raw = read(starter);
            check(text(raw, "request").equals("overlay:" + (client ? "client" : "server") + ".lua")
                    && !raw.get("system").orElseThrow().toJava(Boolean.class) && raw.get("root").isEmpty(),
                    "重载后没有切换引用或错误使用系统身份");
            check(!dirty(starter) && text(original.data(), "title").equals(client ? "初始控制包" : "基础科技"),
                    "清单切换影响旧版本");
            error(wrongSide, "KEY_NOT_FOUND");
            error(open("broken"), "FILE_NOT_FOUND");
            error(open("malformed"), "INVALID_REFERENCE");
            error(open("unknown"), "UNKNOWN_HANDLE");
            var page = read(open("html_entry")).get("root").orElseThrow().toJava(FileRoot.class);
            check(page.getRoots().getFirst().children().getFirst().getImport().orElseThrow()
                    == page.getNickname("Panel").orElseThrow(), "get_build 未直接交付 HTML 文件根");
            if (client) {
                check(gestures.getBridges().get("resolve").getDirtyMark().getAsBoolean()
                        && "KEY_NOT_FOUND".equals(text(resolve(), "errorCode")), "切换项目入口后旧操作表仍有效");
                check(text(node(selector).data(), "value").equals("moved") && !dirty(selector), "未读取移动后的选择页");
                oldSource = issue.apply("command_system", new org.blackhuhu.commandsystem.util.data_object.DataObject(
                        Map.of("request", "custom_gui_setting/gui.json")));
                check(text(read(oldSource), "value").equals("edited"), "旧选择页被改写");
            }
            graph = open("graph");
            plain = open("plain");
            oldGraph = node(graph);
            check(content(oldGraph).equals("return 1") && !dirty(graph), "本地根节点错误");
            var note = read(plain);
            check(note.values().keySet().equals(Set.of("content")) && text(note, "content").equals("raw-1")
                    && !dirty(plain), "普通文件结果被包装或数据不正确");
        }, Thread::startVirtualThread);
        step = 2;
    }

    private static String content(FileWebImport root) {
        return text(root.getNickname("child").orElseThrow().data(), "content");
    }

    boolean tick() throws IOException {
        if (work != null) {
            if (!work.isDone()) return false;
            work.join();
            work = null;
        }
        switch (step) {
            case 0 -> work = CompletableFuture.runAsync(this::initial, Thread::startVirtualThread);
            case 1, 8 -> { return true; }
            case 2 -> Files.writeString(DIR.resolve("lib.lua"), "return 2");
            case 3 -> {
                if (!dirty(graph)) return false;
                check(!dirty(plain) && !dirty(starter), "修改子文件污染其他键");
                work = CompletableFuture.runAsync(() -> check(content(node(graph)).equals("return 2")
                        && content(oldGraph).equals("return 1") && !dirty(graph), "子文件刷新失败"), Thread::startVirtualThread);
            }
            case 4 -> Files.writeString(DIR.resolve("note.plainfile"), "raw-2");
            case 5 -> {
                if (!dirty(plain)) return false;
                work = CompletableFuture.runAsync(() -> check(text(read(plain), "content").equals("raw-2")
                        && !dirty(plain) && !dirty(graph), "普通文件刷新失败"), Thread::startVirtualThread);
            }
            case 6 -> {
                if (!client) return true;
                Files.writeString(DIR.resolveSibling("custom_gui_setting/gui.json"), "{\"value\":\"edited\",\"revision\":2}");
            }
            case 7 -> {
                if (!dirty(oldSource)) return false;
                check(!dirty(selector), "旧文件变化污染已切换到新路径的键");
            }
            default -> throw new AssertionError(step);
        }
        step++;
        return false;
    }

    void revoked() {
        check(dirty(starter), "断线后未撤销授权");
        try { oldGraph.data(); throw new AssertionError("get_build 旧节点在断线后仍可访问"); }
        catch (IllegalStateException expected) { }
    }
}

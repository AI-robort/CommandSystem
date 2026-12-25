package org.blackhuhu.commandsystem.database;

import org.blackhuhu.commandsystem.api.subsystem.html.file.FileNode;
import org.blackhuhu.commandsystem.api.subsystem.html.file.FileRoot;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebImport;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;

/** 玩家只通过 file_web 获得根和脏状态。文件写入用于模拟外部编辑。 */
final class FileWebScenario {
    private static final Path DIR = Path.of("config/command_system/web-check");
    private final BiFunction<String, DataObject, DataHandle> issue;
    private BiFunction<String, DataObject, DataHandle> peer;
    private final boolean client;
    private DataHandle main, another, other, unrelated, resource, counted, countedOther;
    private FileWebHandle original, originalResource, peerView;
    private FileWebImport oldNode;
    private DataHandle page;
    private FileRoot oldPage, otherPage;
    private FileNode oldItem;
    private CompletableFuture<Void> work;
    private int step;
    private long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);

    FileWebScenario(BiFunction<String, DataObject, DataHandle> issue, boolean client) {
        this.issue = issue;
        this.peer = issue;
        this.client = client;
    }

    void secondPlayer(BiFunction<String, DataObject, DataHandle> player) { peer = player; }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError("file_web " + message);
    }

    private static String text(DataObject data, String key) {
        return data.get(key).orElseThrow(() -> new AssertionError("缺少 " + key + "，已有 " + data.values().keySet()))
                .toJava(String.class);
    }

    private static DataObject request(Object path) {
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("root", path));
    }

    private DataHandle open(String path) {
        return open(issue, path);
    }

    private static DataHandle open(BiFunction<String, DataObject, DataHandle> caller, String path) {
        var handle = caller.apply("file_web", request(path));
        check("200".equals(handle.key().orElseThrow()) && handle.getBridges().keySet().equals(Set.of("read")),
                "未按约定签发 " + path);
        return handle;
    }

    private static boolean dirty(DataHandle handle) {
        return handle.getBridges().get("read").getDirtyMark().getAsBoolean();
    }

    private static CompletableFuture<FileWebHandle> read(DataHandle handle) {
        return handle.get("read", null).thenApply(FileWebScenario::web).toCompletableFuture().orTimeout(10, TimeUnit.SECONDS);
    }

    private static FileWebHandle web(DataObject answer) {
        if (answer.get("errorCode").isPresent()) throw new AssertionError("file_web " + text(answer, "errorCode"));
        return answer.get("root").orElseThrow().toJava(FileWebHandle.class);
    }

    private static void error(DataHandle handle, String code) {
        var data = handle.get("read", null).toCompletableFuture().orTimeout(10, TimeUnit.SECONDS).join();
        check(code.equals(text(data, "errorCode")) && data.get("root").isEmpty() && dirty(handle),
                "读取失败时应返回 " + code + "，实际 " + text(data, "errorCode"));
    }

    private static void write(String path, String text) throws IOException {
        Files.writeString(DIR.resolve(path), text);
    }

    private void prepare() throws IOException {
        Files.createDirectories(DIR.resolve("lib"));
        write("main.lua", """
                --[=[
                import ghost.lua as ghost
                ]=]
                local s = [[
                import never.lua as never
                ]]
                import lib/a.lua as a
                import 'lib/b.lua' as b
                import "./lib/a.lua" as again
                return a + b
                """);
        write("lib/a.lua", "import ../common.lua as shared\nreturn shared");
        write("lib/b.lua", "import .././common.lua as dep\nreturn dep");
        write("common.lua", "return 1");
        write("other.lua", "import common.lua as dep");
        write("single.lua", "return 9");
        write("loop.json", "{\"import\":{\"next\":\"loop2.json\"}}");
        write("loop2.json", "{\"import\":[\"./loop.json\"]}");
        write("forbidden.json", "{\"import\":\"../../other.json\"}");
        write("broken.lua", "import missing.lua as missing");
        write("conflict.lua", "import single.lua as a\nimport common.lua as a");
        write("test.html", """
                <!-- <import path='bad.css'/> -->
                <import path='style.css' as='style'/>
                <import path='style.css' name='another'/>
                <import>
                  'style.css' as third
                  single.lua as script
                </import>
                """);
        write("conflict.html", "<import path='style.css' as='bad'/><import path='single.lua' as='bad'/>");
        write("style.css", ".ok { color: green; }");
        HtmlFileScenario.prepare(DIR);
        write("one.json", "{\"import\":{\"counter\":\"value.webprobe\",\"alias\":\"./value.webprobe\"}}");
        write("two.json", "{\"import\":\"value.webprobe\"}");
        write("value.webprobe", "v1");
        for (var path : new Object[]{"../secret.lua", "", "cache/private.lua", "custom/private.lua", "builtin/private.lua",
                "C:/secret.lua", "/main.lua", "resource:bad:../cross.json", 7L}) {
            check(issue.apply("file_web", request(path)).getBridges().isEmpty(), "签发非法路径 " + path);
        }
        main = open("web-check/main.lua");
        page = open("web-check/index.html");
        another = open(peer, "command_system:web-check/./main.lua");
        other = open(peer, "web-check/other.lua");
        unrelated = open("web-check/single.lua");
        counted = open("web-check/one.json");
        countedOther = open(peer, "web-check/two.json");
        resource = open("resource:commandsystem:defaults/build.json");
    }

    private static void verifyCounter(FileWebHandle graph, long count) {
        var data = graph.get("value.webprobe").orElseThrow();
        check(data.get("parses").orElseThrow().toJava(Long.class) == count, "公共文件重复解析或没有刷新");
    }

    private void initial() {
        var first = read(main);
        var same = read(another);
        var second = read(other);
        var left = read(counted);
        var right = read(countedOther);
        original = first.join();
        var root = original.root();
        var a = root.getNickname("a").orElseThrow();
        var b = root.getNickname("b").orElseThrow();
        var common = a.getNickname("shared").orElseThrow();
        oldNode = common;
        check(root.path().equals("main.lua") && root.parents().isEmpty()
                && root.imports().equals(List.of("lib/a.lua", "lib/b.lua", "./lib/a.lua")), "声明顺序或注释识别错误");
        check(root.children().equals(List.of(a, b)) && root.getNickname("again").orElseThrow() == a,
                "多个别名没有共享同一个子节点");
        check(b.getNickname("dep").orElseThrow() == common && common.parents().equals(List.of(a, b))
                && root.getNickname("missing").isEmpty() && a.getNickname("dep").isEmpty(), "别名范围或父节点错误");
        check(original.node("lib/../common.lua").orElseThrow() == common
                && original.node(a.path()).orElseThrow() == a && original.node("other.lua").isEmpty()
                && original.get("../../secret.lua").isEmpty(), "查路径越出本次根或未规范化");
        check(second.join().node("common.lua").orElseThrow().parents().size() == 1, "反向引用泄漏其他根");
        check(text(root.data(), "content").contains("import lib/a.lua")
                && !text(root.data(), "source").contains("import lib/a.lua"), "Lua 导入没有独立于原文处理");
        check(text(root.data().get("import").orElseThrow().toJava(DataObject.class), "b").equals("lib/b.lua"), "别名数据错误");
        common.data().put("content", "bad");
        check(text(same.join().get("common.lua").orElseThrow(), "content").equals("return 1"), "数据副本污染公共节点");
        try {
            root.children().clear();
            throw new AssertionError("允许修改子节点列表");
        } catch (UnsupportedOperationException expected) { }
        check(read(unrelated).join().root().children().isEmpty(), "无 import 的独立根");
        verifyCounter(left.join(), 1);
        verifyCounter(right.join(), 1);
        check(left.join().root().getNickname("counter").orElseThrow() == left.join().root().getNickname("alias").orElseThrow(),
                "JSON 同目标别名");
        var loop = read(open("web-check/loop.json")).join().root();
        check(loop.getNickname("next").orElseThrow().children().getFirst() == loop && loop.parents().size() == 1,
                "循环引用丢失");
        var html = read(open("web-check/test.html")).join().root();
        check(html instanceof FileRoot file && file.getRoots().isEmpty(), "纯导入 HTML 应保留空模板");
        oldPage = HtmlFileScenario.verify(read(page).join());
        oldItem = oldPage.getRoots().getFirst().children().getFirst();
        otherPage = (FileRoot) read(open(peer, "web-check/index.html")).join().root();
        check(otherPage != oldPage && otherPage.getRoots().getFirst().getRoot() == otherPage, "跨授权复用了文件视图");
        error(open("web-check/broken-block.html"), "INVALID_IMPORT");
        error(open("web-check/broken-style.html"), "INVALID_IMPORT");
        error(open("web-check/bad-path.html"), "INVALID_PATH");
        error(open("web-check/css-escape.html"), "INVALID_PATH");
        error(open("web-check/bad-alias.html"), "DUPLICATE_ALIAS");
        var style = html.getNickname("style").orElseThrow();
        check(html.children().size() == 2 && style.children().isEmpty()
                && html.getNickname("another").orElseThrow() == style && html.getNickname("third").orElseThrow() == style
                && html.getNickname("script").orElseThrow().path().equals("single.lua"), "HTML 依赖或 CSS 叶节点错误");
        var pack = read(open("resource:commandsystem:control_pack/starter/ui/main.json")).join().root();
        check(pack.getNickname("main").orElseThrow().path().equals("pages/main.html"), "包内相对路径错误");
        if (client) {
            var page = read(open("command_system:custom_gui_setting/gui.json")).join().root();
            check(page.getNickname("main").orElseThrow().children().getFirst().path().equals("packs.css"), "真实选择页依赖错误");
        }
        originalResource = read(resource).join();
        error(open("web-check/forbidden.json"), "INVALID_PATH");
        error(open("web-check/broken.lua"), "FILE_NOT_FOUND");
        error(open("web-check/conflict.lua"), "INVALID_IMPORT");
        error(open("web-check/conflict.html"), "DUPLICATE_ALIAS");
        error(open("web-check/unregistered.unknown"), "NO_PARSER");
        check(!dirty(main) && !dirty(another) && !dirty(other) && !dirty(unrelated), "首次读取没有置净");
    }

    boolean tick() throws IOException {
        if (System.nanoTime() > deadline) throw new AssertionError("file_web 超时 " + step);
        if (work != null) {
            if (!work.isDone()) return false;
            work.join();
            work = null;
        }
        switch (step) {
            case 0 -> {
                prepare();
                work = CompletableFuture.runAsync(this::initial, Thread::startVirtualThread);
            }
            case 1 -> {
                write("common.lua", "return 2");
                write("value.webprobe", "v2");
            }
            case 2 -> {
                if (!dirty(main) || !dirty(another) || !dirty(other) || !dirty(counted) || !dirty(countedOther)
                        || !dirty(page)) return false;
                check(!dirty(unrelated) && !dirty(resource), "无关根被置脏");
                work = CompletableFuture.runAsync(() -> {
                    var left = read(counted);
                    var right = read(countedOther);
                    verifyCounter(left.join(), 2);
                    peerView = right.join();
                    verifyCounter(peerView, 2);
                    var current = read(main).join();
                    var updated = (FileRoot) read(page).join().root();
                    check(text(updated.getScripts().getLast().imports().get("inner").data(), "content").equals("return 2")
                            && text(oldPage.getScripts().getLast().imports().get("inner").data(), "content").equals("return 1")
                            && !dirty(page), "HTML 脚本依赖刷新影响旧快照");
                    check(!dirty(main) && dirty(another) && dirty(other), "读取一个句柄影响其他句柄的脏状态");
                    check(text(current.get("common.lua").orElseThrow(), "content").equals("return 2")
                            && text(oldNode.data(), "content").equals("return 1"), "新旧版本混合");
                    read(another).join();
                    read(other).join();
                }, Thread::startVirtualThread);
            }
            case 3 -> {
                write("main.lua", "import single.lua as only");
                write("outer.css", ".new { color: blue; }");
            }
            case 4 -> {
                if (!dirty(main) || !dirty(another) || !dirty(page)) return false;
                work = read(main).thenCombine(read(page), (g, web) -> {
                    check(g.node("common.lua").isEmpty() && g.root().getNickname("only").isPresent(), "未移除旧依赖");
                    var style = ((FileRoot) web.root()).getStyles().getFirst();
                    check(style.source().contains(".new") && style.imports().isEmpty()
                            && oldPage.getStyles().getFirst().source().contains(".old"), "HTML 样式重载失败");
                    return null;
                });
            }
            case 5 -> write("lib/panel.html", "<lua>broken");
            case 6 -> {
                if (!dirty(page)) return false;
                check(!dirty(main) && !dirty(other), "修改子页面污染独立脚本");
                work = CompletableFuture.runAsync(() -> {
                    error(page, "INVALID_IMPORT");
                    check(oldItem.getImport().orElseThrow().getRoots().getFirst().getImport().orElseThrow() == oldPage,
                            "失败刷新破坏了已发布的文件环");
                }, Thread::startVirtualThread);
            }
            case 7 -> {
                write("lib/panel.html", "\uFEFF<style src='../style.css'/><lua src='../single.lua' as='external'/>"
                        + "<template><text text='recovered'/></template>");
                work = read(page).thenAccept(web -> {
                    var root = (FileRoot) web.root();
                    var panel = root.getRoots().getFirst().children().getFirst().getImport().orElseThrow();
                    check(root.parents().isEmpty() && panel.getNickname("owner").isEmpty()
                            && panel.getRoots().size() == 1 && panel.getRoots().getFirst().getAttributes()
                            .get("text").equals("recovered"), "子页面恢复后未切换模板或旧引用仍存在");
                    check(panel.getStyles().getFirst().origin() == web.node("style.css").orElseThrow()
                            && panel.getScripts().getFirst().origin() == panel.getNickname("external").orElseThrow()
                            && panel.getScripts().getFirst().source().equals("return 9")
                            && !dirty(page), "嵌入 src 未相对声明文件解析或恢复后仍脏");
                });
            }
            case 8 -> Files.delete(DIR.resolve("common.lua"));
            case 9 -> {
                if (!dirty(other)) return false;
                check(!dirty(main) && !dirty(unrelated), "已删除的引用继续通知");
                work = CompletableFuture.runAsync(() -> error(other, "FILE_NOT_FOUND"), Thread::startVirtualThread);
            }
            case 10 -> {
                write("common.lua", "return 3");
                // 文件重建通知可能恰好在解析期间到达，只对这次未交付的读取沿原授权重读一次。
                work = other.get("read", null).thenCompose(answer ->
                        answer.get("errorCode").isPresent() && "REAPPLY".equals(text(answer, "errorCode"))
                                ? read(other) : CompletableFuture.completedFuture(web(answer)))
                        .thenAccept(g -> check(text(g.get("common.lua").orElseThrow(), "content").equals("return 3")
                                && !dirty(other), "依赖恢复失败")).toCompletableFuture().orTimeout(10, TimeUnit.SECONDS);
            }
            case 11, 13 -> { return true; }
            case 12 -> check(!dirty(resource) && !dirty(main) && !dirty(unrelated), "资源重载污染了本地根");
            default -> throw new AssertionError(step);
        }
        step++;
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        return false;
    }

    void afterReload() {
        check(step == 11 && dirty(resource), "未收到资源重载");
        work = CompletableFuture.runAsync(() -> {
            var graph = read(resource).join();
            check(text(graph.root().data(), "starter").startsWith("test:build-request:")
                    && text(originalResource.root().data(), "starter").startsWith("resource:"), "资源快照没有隔离");
            String base = "resource:commandsystem:control_pack/examples/";
            error(open(base + "red/escape.json"), "INVALID_PATH");
            error(open(base + "blue/legacy.diskonly"), "NO_READER");
            var extra = read(open(base + "blue/memory.webprobe")).join().root().data();
            check(extra.get("memory").orElseThrow().toJava(Boolean.class)
                    && text(extra, "content").equals("from resource"), "自定义后缀绕过内存读取器");
            var within = read(open(base + "blue/scripts/main.lua")).join();
            var lib = within.root().getNickname("lib").orElseThrow();
            check(lib.path().equals("../shared.lua") && within.node(lib.path()).orElseThrow() == lib
                    && text(lib.data(), "content").equals("return 12"), "包内上级引用无法回查");
        }, Thread::startVirtualThread);
        step = 12;
    }

    CompletableFuture<Void> disconnectDuringLoad(Runnable disconnect, Executor server) throws IOException {
        write("waiting.webprobe", "wait");
        write("late.lua", "return 42");
        var gate = peer.apply("test:web-gate", null);
        var first = open("web-check/waiting.webprobe").get("read", null).toCompletableFuture();
        return gate.get("entered", null).thenCompose(entered -> {
            check(entered.get("errorCode").isEmpty() && !first.isDone(), "首个账号没有停在解析中");
            var waiting = read(open(peer, "web-check/waiting.webprobe"));
            return CompletableFuture.runAsync(disconnect, server)
                    .thenCompose(ignored -> gate.get("resume", null))
                    .thenCompose(ignored -> first.thenCombine(waiting, (old, live) -> {
                        check("REAPPLY".equals(text(old, "errorCode")) && old.get("root").isEmpty(), "迟到的图交给了旧账号");
                        var child = live.root().getNickname("late").orElseThrow();
                        check("return 42".equals(text(child.data(), "content")), "发起者断线影响了等待者");
                        return (Void) null;
                    }));
        }).toCompletableFuture().orTimeout(15, TimeUnit.SECONDS);
    }

    void revoked() {
        check(dirty(main), "失效后没有置脏");
        try { original.root(); throw new AssertionError("旧文件网仍可读"); }
        catch (IllegalStateException expected) { }
        try { oldNode.getNickname("any"); throw new AssertionError("旧节点仍可读"); }
        catch (IllegalStateException expected) { }
        try { oldPage.getStyles(); throw new AssertionError("失效授权仍可访问 HTML 嵌入"); }
        catch (IllegalStateException expected) { }
        try { oldPage.getLuaSource(); throw new AssertionError("失效授权仍可访问 Lua 源码"); }
        catch (IllegalStateException expected) { }
        try { oldPage.getLuaImports(); throw new AssertionError("失效授权仍可访问脚本依赖"); }
        catch (IllegalStateException expected) { }
        try { oldItem.getImport(); throw new AssertionError("失效授权仍可访问模板节点"); }
        catch (IllegalStateException expected) { }
        if (!client) {
            check(otherPage.getRoots().getFirst().children().getFirst().getImport().isPresent(), "另一个账号的 HTML 授权失效");
            verifyCounter(peerView, 2);
            check(!dirty(countedOther), "一个玩家退出使另一个账号的桥失效");
        }
    }
}

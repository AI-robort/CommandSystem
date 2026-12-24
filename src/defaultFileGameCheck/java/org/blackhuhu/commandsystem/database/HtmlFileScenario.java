package org.blackhuhu.commandsystem.database;

import org.blackhuhu.commandsystem.api.subsystem.html.file.FileRoot;
import org.blackhuhu.commandsystem.api.subsystem.lua.LuaFile;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebHandle;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** 文件写入模拟外部编辑。所有断言都使用 file_web 或 get_build 授予的文件根。 */
final class HtmlFileScenario {
    private HtmlFileScenario() {}

    static void prepare(Path dir) throws IOException {
        Files.writeString(dir.resolve("index.html"), """
                <!-- <import path="not-real.html"/> -->
                <import path="lib/panel.html" as="Panel"/>
                <import>
                  ./lib/panel.html as popup
                  outer.css as theme
                  lib/a.lua as outside
                </import>
                <style>
                   @import 'style.css';
                   .x > .y { content: "<import path='bad.css'/> &amp;"; }
                </style>
                <css>.ok { color: red }</css>
                <lua>
                   -- import ignored.lua as never
                   import './common.lua' as inner
                   local text = "<import path='bad.lua'/>"
                   if 1 < 2 then error("读取文件网不能执行脚本") end
                </lua>
                <template>
                  <div id="main" style="margin: 2px; color: black; label: 'a;b'" color="white" openPanel:="open(data)">
                    <Panel/>
                    <import path="lib/./panel.html"><text text="投影"/></import>
                    <popup/>
                    <text text="literal := text"/>
                    <text text:="title" onclick="notLua()"/>
                  </div>
                  <text text="end"/>
                </template>
                """);
        Files.writeString(dir.resolve("lib/panel.html"), """
                <import path="../index.html" as="owner"/>
                <template><owner/><div>文字 &amp; 内容</div></template>
                """);
        Files.writeString(dir.resolve("outer.css"), """
                /* @import 'ghost.css'; */
                @import url("style.css");
                .old {content: "@import 'never.css';"}
                """);
        Files.writeString(dir.resolve("broken-block.html"), "<lua>if x < 2 then");
        Files.writeString(dir.resolve("broken-style.html"), "<style>/* missing end </style>");
        Files.writeString(dir.resolve("bad-path.html"), "<lua>import ../../outside.lua as escaped</lua>");
        Files.writeString(dir.resolve("css-escape.html"), "<style>@import '../../outside.css';</style>");
        Files.writeString(dir.resolve("bad-alias.html"), """
                <import path="lib/a.lua" as="script"/>
                <lua>import common.lua as script</lua>
                """);
    }

    static FileRoot verify(FileWebHandle handle) {
        var page = (FileRoot) handle.root();
        var panel = (FileRoot) page.getNickname("Panel").orElseThrow();
        check(page.path().equals("index.html") && page.getPath().equals(page.path()), "逻辑路径");
        check(page.getRoots().size() == 2 && page.getRoots().getLast().getTag().equals("text"), "多个顶层标签");
        check(panel == handle.node("lib/panel.html").orElseThrow()
                && panel == page.getNickname("popup").orElseThrow(), "别名身份");
        check(panel.parents().equals(List.of(page)) && page.parents().equals(List.of(panel)), "文件环");
        check(panel.getRoots().getFirst().getImport().orElseThrow() == page, "循环中的 HTML 目标");
        check(panel.getRoots().getLast().children().getFirst().getAttributes().get("text").equals("文字 & 内容"), "文本节点");
        var box = page.getRoots().getFirst();
        var items = box.children();
        check(box.getRoot() == page && box.getParent().isEmpty() && items.size() == 5, "自闭合节点顺序");
        for (var item : items.subList(0, 3))
            check(item.getParent().orElseThrow() == box && item.getRoot() == page
                    && item.getImport().orElseThrow() == panel, "文件节点和导入目标隔离");
        check(items.get(1).children().getFirst().getAttributes().get("text").equals("投影"), "导入标签内容");
        check(box.getLuaBindings().equals(Map.of("openPanel", "open(data)"))
                && items.get(3).getLuaBindings().isEmpty()
                && items.get(4).getLuaBindings().equals(Map.of("text", "title")), "绑定标记或原名");
        check(items.get(4).getAttributes().get("text:").equals("title") && items.get(4).getImport().isEmpty(), "原始属性");
        var values = box.getRenderData();
        check(values.get("margin").orElseThrow().toJava(String.class).equals("2px")
                && values.get("label").orElseThrow().toJava(String.class).equals("'a;b'")
                && values.get("openPanel").isEmpty(), "内联样式或绑定隔离");
        values.put("color", "changed");
        check(box.getRenderData().get("color").orElseThrow().toJava(String.class).equals("white"), "静态数据副本");
        var styles = page.getStyles();
        var theme = handle.node("style.css").orElseThrow();
        check(styles.size() == 3 && styles.getFirst().origin() == page.getNickname("theme").orElseThrow()
                && styles.getFirst().imports().equals(List.of(theme)) && styles.get(1).origin() == page
                && styles.get(1).imports().equals(List.of(theme)) && styles.get(1).source().contains("&amp;")
                && styles.get(2).source().contains("red"), "CSS 嵌入顺序、路径或原文");
        var scripts = page.getScripts();
        var external = scripts.getFirst();
        var inline = scripts.getLast();
        var common = handle.node("common.lua").orElseThrow();
        check(common instanceof LuaFile && page.getLuaImports().size() == 2
                && page.getLuaImports().get("inner") == common
                && page.getLuaImports().get("outside").getLuaImports().get("shared") == common,
                "Lua 视图未复用脚本节点，或将样式与循环模板纳入了依赖");
        String compiled = page.getLuaSource();
        check(compiled.contains("open(data)") && compiled.contains("return title")
                && compiled.contains("_ENV[\"") && !compiled.contains("<template>")
                && !page.data().get("content").orElseThrow().toJava(String.class).contains("_ENV["),
                "HTML 未分离嵌入方法或改动文件原文");
        try { page.getLuaImports().clear(); throw new AssertionError("代码依赖表可写"); }
        catch (UnsupportedOperationException expected) {}
        check(scripts.size() == 2 && external.alias().equals("outside")
                && external.origin() == page.getNickname("outside").orElseThrow()
                && external.imports().get("shared") == common && inline.origin() == page
                && inline.imports().get("inner") == common && page.getNickname("inner").orElseThrow() == common,
                "脚本依赖图");
        check(inline.source().contains("if 1 < 2") && inline.source().contains("<import path='bad.lua'/>")
                && !inline.source().contains("import './common.lua'") && inline.source().lines().count() == 5, "脚本原文和行号");
        try { items.clear(); throw new AssertionError("HTML 子节点列表可写"); }
        catch (UnsupportedOperationException expected) {}
        try { inline.imports().clear(); throw new AssertionError("脚本依赖可写"); }
        catch (UnsupportedOperationException expected) {}
        return page;
    }

    private static void check(boolean success, String detail) {
        if (!success) throw new AssertionError("HTML 文件网 " + detail);
    }
}

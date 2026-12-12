package org.blackhuhu.commandsystem.api;

import org.blackhuhu.commandsystem.api.database.file_web.RegisterWebNodeFactory;
import org.blackhuhu.commandsystem.api.database.file_web.detail_file.LuaFileDetail;
import org.blackhuhu.commandsystem.api.html.css.CssCombinator;
import org.blackhuhu.commandsystem.api.html.css.CssRule;
import org.blackhuhu.commandsystem.api.html.css.CssRuleList;
import org.blackhuhu.commandsystem.api.html.file.ElementData;
import org.blackhuhu.commandsystem.api.html.file.HtmlImport;
import org.blackhuhu.commandsystem.api.html.file.ParsedFile;
import org.blackhuhu.commandsystem.api.html.file.TextData;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.html.css.SimpleCssParser;
import org.blackhuhu.commandsystem.subsystem.html.file.CssFileNodeFactory;
import org.blackhuhu.commandsystem.subsystem.html.file.HtmlFileNodeFactory;
import org.blackhuhu.commandsystem.subsystem.html.file.SimpleHtmlParser;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 文件候选快照检查。无需游戏、Lua 解释器或页面实例。 */
public final class HtmlFileCheck {
    private static final HtmlFileNodeFactory HTML = new HtmlFileNodeFactory();
    private static final CssFileNodeFactory CSS = new CssFileNodeFactory();
    private static final String PATH = "pages/main.html";

    public static void main(String[] args) throws IOException {
        registration(HTML.getClass(), "html");
        registration(CSS.getClass(), "css");
        check(HTML.type() == ParsedFile.class && CSS.type() == CssRuleList.class, "文件网入口类型");
        syntax();
        features();
        styles();
        failures();
        System.out.println("HtmlFileCheck passed");
    }

    private static void registration(Class<?> type, String suffix) {
        var annotation = type.getAnnotation(RegisterWebNodeFactory.class);
        check(type.isAnnotationPresent(Version.class) && annotation.side() == Side.CLIENT
                && annotation.suffix().equals(suffix), "仅客户端登记 " + suffix);
    }

    private static void syntax() throws IOException {
        String source = "\uFEFF" + """
                <!-- <lua> 注释中的模块不能跨行吃掉真实内容 -->
                <import>
                    "ui files/panel.html" as Info-Panel
                    utils.lua as utils
                    style.css
                </import>
                <import><html path="legacy.html"/><lua path="info.lua" as="info"/></import>
                <parameters>Count Label</parameters>
                <css>.blue > text { color: Navy }</css>
                <lua>import "util2.lua" as util2
                Count = 0
                Label = "x &amp; y"
                function ready() return Count < 10 and Count > -1 end</lua>
                <template>
                    <DIV CLASS="blue" if="Count" onClick="Count = Count + 1">甲 <text text:="Label"/> <!-- 略 -->乙</DIV>
                    <Info-Panel Count:="Count"/>
                    <import path="child.html"><slot/></import>
                </template>
                """;
        ParsedFile file = parse(source);
        check(file.path().equals(PATH) && parse(source).equals(file), "相同内容快照可复用");
        check(file.parameterKeys().equals(Set.of("Count", "Label")), "参数保留大小写");
        check(file.importDeclarations().size() == 5 && file.importDeclarations().getFirst().equals(
                new HtmlImport("ui files/panel.html", "Info-Panel", HtmlImport.Kind.HTML)), "顶层声明与旧式声明合并");
        check(HTML.imports(file).equals(List.of("ui files/panel.html", "utils.lua", "style.css", "legacy.html",
                "info.lua", "child.html", "util2.lua")), "文件图包含顶层、模板和内联脚本依赖");
        check(file.luaSource().contains("Count < 10 and Count > -1") && file.luaSource().contains("x &amp; y")
                && file.luaSource().startsWith("import "), "内联脚本保留原文");
        var lua = (LuaFileDetail) file;
        check(lua.imports().equals(Map.of("utils.lua", "utils", "info.lua", "info", "util2.lua", "util2"))
                && !lua.source().contains("import ") && lua.source().contains("Count = Count + 1")
                && !file.luaSource().contains("Count = Count + 1"), "代码页只装载 Lua 并附加模板事件");
        var children = file.template().children();
        var div = (ElementData) children.getFirst();
        check(children.size() == 3 && div.tag().equals("div") && div.attrs().get("if").equals("Count")
                && div.attrs().get("onclick").equals("Count = Count + 1"), "分域属性与事件不提前绑定");
        check(div.children().size() == 4 && ((TextData) div.children().get(0)).text().equals("甲 ")
                && ((ElementData) div.children().get(1)).attrs().get("text:").equals("Label")
                && ((TextData) div.children().get(2)).text().equals(" "), "混排内容保留行内空格");
        check(HtmlFileNodeFactory.css(file).rules().getFirst().combinators().equals(List.of(CssCombinator.CHILD)),
                "页面内样式按同一套语法解析");
        readOnly(children::clear);
        readOnly(div.attrs()::clear);
        readOnly(lua.imports()::clear);
        readOnly(file.parameterKeys()::clear);
        readOnly(file.importDeclarations()::clear);
    }

    private static void features() throws IOException {
        String markup = "<template><div x='a' y='b'/></template>";
        var first = parse("<import>p.html as panel</import><parameters>One Two</parameters>" + markup);
        var second = parse("<import path='p.html' name='panel'/><parameters>\nTwo One</parameters>"
                + "<template><div y='b' x='a'/></template>");
        check(first.equals(second), "声明位置、属性和参数顺序不影响快照");
        var plain = parse(markup);
        var styled = parse("<style>div{color:red}</style>" + markup);
        check(plain.features().template().equals(styled.features().template())
                && !plain.features().css().equals(styled.features().css())
                && ((LuaFileDetail) plain).source().equals(((LuaFileDetail) styled).source()), "样式独立更新");
        check(plain.features().lua().digest().equals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
                "空脚本使用 UTF-8 SHA-256");
    }

    private static void styles() throws IOException {
        var parser = new SimpleCssParser();
        String text = "/*注释*/ @media test { .hidden { color: Red } } "
                + "div#main span > .panel + button:focus ~ :hover, #other {COLOR:red;color:Blue; w:10px}";
        var rules = parser.parse(text);
        var first = rules.getFirst();
        check(rules.size() == 2 && first.executor() == rules.getLast().executor(), "分组共享声明块并跳过 @media");
        check(first.executor().declarations().equals(Map.of("color", "Blue", "w", "10px")), "同名属性以后者为准");
        check(first.selector().equals(List.of("div#main", "span", ".panel", "button", "*"))
                && first.combinators().equals(List.of(CssCombinator.DESCENDANT, CssCombinator.CHILD,
                        CssCombinator.ADJACENT_SIBLING, CssCombinator.GENERAL_SIBLING)), "四种连接关系");
        check(first.exactSpecificity().equals(new CssRule.Specificity(1, 3, 3)) && first.specificity() == 133
                && first.pseudoClasses().equals(Set.of("focus", "hover")), "三项计数和旧权重");
        byte[] bytes = ("\uFEFF" + text).getBytes(StandardCharsets.UTF_8);
        var sheet = CSS.parse("common.css", bytes);
        check(sheet.file().equals("common.css") && sheet.rules().equals(rules), "UTF-8 文件与内联解析一致");
        readOnly(rules::clear);
        readOnly(sheet.rules()::clear);
        readOnly(first.executor().declarations()::clear);
    }

    private static void failures() throws IOException {
        var parser = new SimpleHtmlParser();
        for (String source : List.of("<unknown/>", "<template/><template/>", "<style/><css/><template/>",
                "<template><text>必须自闭合</text></template>", "<parameters a='1'/><template/>",
                "<parameters>Count count</parameters><template/>", "<parameters>onClick</parameters><template/>",
                "<parameters>local</parameters><template/>", "<template><parameters/></template>",
                "<lua>if a < b then</template>", "<import>p.lua</import><template/>",
                "<import>p.css as theme</import><template/>", "<import>p.html as Panel\nq.html as panel</import><template/>",
                "<import>a.lua as a\na.lua as b</import><template/>", "<import>p.lua as if</import><template/>",
                "<template>" + "<div>".repeat(257) + "</div>".repeat(257) + "</template>")) {
            try {
                parser.parse(PATH, source);
                throw new AssertionError("错误 HTML 已通过: " + source);
            } catch (IllegalArgumentException expected) {
                check(expected.getMessage().contains(PATH), "语法错误包含文件路径");
            }
        }
        for (String source : List.of("div { color:red", ".a > { a:b }", "div {broken}", ".a,,.b {color:red}")) {
            try {
                new SimpleCssParser().parse(source);
                throw new AssertionError("错误 CSS 已通过: " + source);
            } catch (IllegalArgumentException expected) {
                // 拒绝整份候选内容。
            }
        }
        for (byte[] bytes : List.of(new byte[]{(byte) 0xc3, 0x28},
                "<style>div {</style><template/>".getBytes(StandardCharsets.UTF_8),
                "<import>a.lua as a</import><lua>import b.lua as a</lua><template/>".getBytes(StandardCharsets.UTF_8))) {
            try {
                HTML.parse(PATH, bytes);
                throw new AssertionError("错误文件已通过");
            } catch (IOException expected) {
                check(expected.getMessage().contains(PATH), "文件网诊断包含路径");
            }
        }
    }

    private static ParsedFile parse(String source) throws IOException {
        return HTML.parse(PATH, source.getBytes(StandardCharsets.UTF_8));
    }

    private static void readOnly(Runnable change) {
        try {
            change.run();
            throw new AssertionError("共享快照不允许修改");
        } catch (UnsupportedOperationException expected) {
            // 预期只读。
        }
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}

package org.blackhuhu.commandsystem.subsystem.file_web;

import org.blackhuhu.commandsystem.api.database.file.FileWebDocumentParser;
import org.blackhuhu.commandsystem.api.subsystem.file_web.RegisterFileWebParser;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.html.file.EmbeddingFactory;
import org.blackhuhu.commandsystem.subsystem.html.file.HtmlDocument;
import org.blackhuhu.commandsystem.subsystem.html.file.HtmlDocument.Block;
import org.blackhuhu.commandsystem.subsystem.html.file.HtmlDocument.Tag;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.TextNode;
import org.jsoup.parser.Parser;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** 每次只解析一份 HTML。所有外部路径都由文件网从声明文件所在目录连接。 */
@Version("1.0")
@RegisterFileWebParser("html")
public final class HtmlWebParser implements FileWebDocumentParser.ScriptProvider {
    private final EmbeddingFactory.Pool factories = new EmbeddingFactory.Pool();
    private static final int MAX_DEPTH = 256;
    private static final Pattern LINE = Pattern.compile(
            "(?:\"([^\"]+)\"|'([^']+)'|([^\\s\"']+))(?:\\s+(?i:as)\\s+(\\S+))?");
    private static final Pattern RAW = Pattern.compile("(?i)<(lua|css|style|script|parameters)(?=[\\s/>])");

    @Override public HtmlDocument parseDocument(DataObject file) throws IOException {
        String source = file.get("content").orElseThrow().toJava(String.class);
        if (source.startsWith("\uFEFF")) source = source.substring(1);
        // XML 模式保留自闭合标签和属性名大小写，避免合并相邻的 text 节点。
        var page = Jsoup.parse(protect(source), "", Parser.xmlParser());
        var builder = new Builder();
        var roots = builder.children(page, 0);
        return new HtmlDocument(builder.imports, builder.aliases, roots, builder.styles, builder.scripts,
                builder.functions.toString(), builder.onLoad);
    }

    /** 先隔离原文块。Lua 比较、字符串中的标签、CSS 选择器和实体原文均不参与标记解析。 */
    private static String protect(String source) throws IOException {
        var raw = RAW.matcher(source);
        var result = new StringBuilder(source.length());
        int copied = 0;
        for (int i = 0; (i = source.indexOf('<', i)) >= 0;) {
            if (source.startsWith("<!--", i)) {
                int end = source.indexOf("-->", i + 4);
                if (end < 0) throw new IOException("HTML 注释未闭合");
                i = end + 3;
                continue;
            }
            int start = i++;
            char quote = 0;
            while (i < source.length()) {
                char c = source.charAt(i++);
                if (quote != 0) {
                    if (c == quote) quote = 0;
                } else if (c == '"' || c == '\'') quote = c;
                else if (c == '>') break;
            }
            if (!raw.region(start, source.length()).lookingAt() || source.charAt(i - 2) == '/') continue;
            var end = Pattern.compile("(?i)</" + raw.group(1) + "\\s*>").matcher(source);
            if (!end.find(i)) throw new IOException("HTML 原文块未闭合 " + raw.group(1));
            result.append(source, copied, i);
            result.append(source.substring(i, end.start()).replace("&", "&amp;").replace("<", "&lt;"));
            copied = end.start();
            i = end.end();
        }
        return result.append(source, copied, source.length()).toString();
    }

    /** 解析器由本端共享，所有构建期间的可变状态均属于本次调用。 */
    private final class Builder {
        private final StringBuilder functions = new StringBuilder();
        private int count;
        private final List<Import> imports = new ArrayList<>();
        private final Map<String, String> aliases = new LinkedHashMap<>();
        private final List<Block> styles = new ArrayList<>();
        private final List<Block> scripts = new ArrayList<>();
        private boolean template;
        private EmbeddingFactory onLoad;

        private List<Tag> children(Element parent, int depth) throws IOException {
            if (depth > MAX_DEPTH) throw new IOException("HTML 标签嵌套过深");
            var result = new ArrayList<Tag>();
            for (var child : parent.childNodes()) {
                if (child instanceof TextNode text && !text.isBlank()) {
                    var attrs = Map.of("text", text.getWholeText());
                    result.add(new Tag("text", "", attrs, Map.of(), attrs, Map.of(), List.of()));
                }
                if (!(child instanceof Element element)) continue;
                String name = element.normalName();
                switch (name) {
                    case "template" -> {
                        if (depth != 0 || template) throw new IOException("重复或嵌套的 template");
                        template = true;
                        if (element.hasAttr("onload:")) {
                            String body = element.attr("onload:");
                            if (body.isBlank()) throw new IOException("模板 onload 绑定为空");
                            onLoad = factories.prepare(Map.of("onload", body), count++, functions).get("onload");
                        }
                        result.addAll(children(element, depth + 1));
                    }
                    case "import" -> {
                        collect(element, depth);
                        if (depth > 0 && element.hasAttr("path") && html(element.attr("path")))
                            result.add(tag(element, element.attr("path"), depth));
                    }
                    case "style", "css", "lua" -> block(element, name.equals("lua"));
                    case "script", "parameters" -> { /* 原文块不属于模板节点。 */ }
                    default -> result.add(tag(element, "", depth));
                }
            }
            return result;
        }

        private Tag tag(Element element, String reference, int depth) throws IOException {
            var attrs = new LinkedHashMap<String, String>();
            var bindings = new LinkedHashMap<String, String>();
            var values = new LinkedHashMap<String, String>();
            if (element.hasAttr("style")) values.putAll(CssWebParser.declarations(element.attr("style")));
            for (var attr : element.attributes()) {
                String key = attr.getKey();
                String value = attr.getValue();
                attrs.put(key, value);
                if (key.endsWith(":") && attr.hasDeclaredValue()) {
                    String field = key.substring(0, key.length() - 1);
                    if (field.isBlank() || value.isBlank()) throw new IOException("空的 Lua 绑定");
                    bindings.put(field, value);
                } else if (!key.equalsIgnoreCase("style")) values.putLast(key, value);
            }
            bindings.keySet().forEach(values::remove);
            var methods = factories.prepare(bindings, count, functions);
            count += methods.size();
            return new Tag(element.normalName(), reference, attrs, bindings, values, methods, children(element, depth + 1));
        }

        private void block(Element element, boolean lua) throws IOException {
            String text = element.wholeText();
            if (element.hasAttr("src")) {
                String path = element.attr("src");
                if (!text.isBlank() || !path.toLowerCase(Locale.ROOT).endsWith(lua ? ".lua" : ".css"))
                    throw new IOException("无效的外部嵌入 " + path);
                declare(path, nickname(element));
            } else if (lua) {
                var script = LuaWebParser.script(text);
                imports.addAll(script.imports());
                scripts.add(new Block("", "", script.source(), script.imports()));
            } else {
                var dependencies = CssWebParser.imports(text);
                imports.addAll(dependencies);
                styles.add(new Block("", "", text, dependencies));
            }
        }

        private static boolean html(String path) { return path.toLowerCase(Locale.ROOT).endsWith(".html"); }

        private static String nickname(Element entry) {
            return entry.hasAttr("name") ? entry.attr("name")
                    : entry.hasAttr("as") ? entry.attr("as") : entry.attr("alias");
        }

        private void declare(String path, String alias) throws IOException {
            if (path.isBlank()) throw new IOException("HTML import 缺少路径");
            imports.add(new Import(path, alias));
            String lower = path.toLowerCase(Locale.ROOT);
            if (html(path) && !alias.isEmpty()) {
                String key = alias.toLowerCase(Locale.ROOT);
                String old = aliases.putIfAbsent(key, alias);
                if (old != null && !old.equals(alias)) throw new IOException("HTML 标签别名冲突 " + alias);
            } else if (lower.endsWith(".css")) styles.add(new Block(path, alias, "", List.of()));
            else if (lower.endsWith(".lua")) scripts.add(new Block(path, alias, "", List.of()));
        }

        private void collect(Element entry, int depth) throws IOException {
            if (depth > MAX_DEPTH) throw new IOException("HTML import 嵌套过深");
            if (entry.hasAttr("path")) {
                declare(entry.attr("path"), nickname(entry));
                return;
            }
            if (!entry.children().isEmpty()) {
                if (!entry.ownText().isBlank()) throw new IOException("不能混用文本导入和子标签");
                for (var child : entry.children()) collect(child, depth + 1);
                return;
            }
            if (entry.wholeText().isBlank()) throw new IOException("HTML import 缺少路径");
            for (String line : entry.wholeText().lines().toList()) {
                if (line.isBlank()) continue;
                var declaration = LINE.matcher(line.strip());
                if (!declaration.matches()) throw new IOException("无效的 HTML 导入 " + line);
                var path = declaration.group(1) != null ? declaration.group(1)
                        : declaration.group(2) != null ? declaration.group(2) : declaration.group(3);
                declare(path, declaration.group(4) == null ? "" : declaration.group(4));
            }
        }
    }
}

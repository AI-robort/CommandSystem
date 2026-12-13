package org.blackhuhu.commandsystem.subsystem.gui_vm.html.file;

import org.blackhuhu.commandsystem.api.sub_system.html.file.ContentNode;
import org.blackhuhu.commandsystem.api.sub_system.html.file.ElementData;
import org.blackhuhu.commandsystem.api.sub_system.html.file.FileFeatures;
import org.blackhuhu.commandsystem.api.sub_system.html.file.HtmlImport;
import org.blackhuhu.commandsystem.api.sub_system.html.file.HtmlParser;
import org.blackhuhu.commandsystem.api.sub_system.html.file.ParsedFile;
import org.blackhuhu.commandsystem.api.sub_system.html.file.TextData;
import org.blackhuhu.commandsystem.api.sub_system.html.register.HtmlRegister;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.data.NodeWatch;
import org.jsoup.nodes.Attribute;
import org.jsoup.nodes.Comment;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.parser.ParseSettings;
import org.jsoup.parser.Parser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 沿用 jsoup 的 XML 标记解析和 HTML 名称规范化，快照不保留 DOM 或组件注册信息。 */
public final class SimpleHtmlParser implements HtmlParser {
    static final int MAX_DEPTH = 256;
    private static final Pattern RAW_MODULE = Pattern.compile(
            "<!--.*?-->|<(lua|style|css|parameters)(?=[\\s>])[^>]*?(?<!/)>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    @Override
    public ParsedFile parse(HtmlRegister registry, String path, String source) {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(source, "source");
        if (path.isBlank() || path.contains("::")) throw failure(path, 0, "文件路径为空或包含模板分隔符 ::");
        if (source.startsWith("\uFEFF")) source = source.substring(1);

        Parser parser = Parser.xmlParser().settings(ParseSettings.htmlDefault)
                .setTrackErrors(32).setTrackPosition(true);
        Document document = parser.parseInput(protectRawModules(path, source), path);
        HtmlImportDeclarations imports = new HtmlImportDeclarations(path);
        Set<String> modules = new HashSet<>();
        ElementData template = null, importRoot = null;
        String style = "";
        String lua = "";
        Set<String> parameters = Set.of();
        for (Node node : document.childNodes()) {
            if (node instanceof Comment || node instanceof TextNode text && text.isBlank()) continue;
            if (!(node instanceof Element element)) throw failure(path, line(node), "顶层只能声明页面模块");
            String tag = element.normalName().equals("css") ? "style" : element.normalName();
            if (!tag.equals("import") && !modules.add(tag)) throw failure(path, line(node), "模块重复: " + tag);
            switch (tag) {
                case "import" -> {
                    imports.collect(element, 0);
                    if (importRoot == null) importRoot = copyMarkup(null, path, element, 0);
                }
                case "style" -> style = rawText(path, element);
                case "lua" -> lua = rawText(path, element);
                case "parameters" -> {
                    // jsoup 跟踪位置使用内部属性，这里只检查页面显式声明的属性。
                    if (!element.attributes().asList().isEmpty()) {
                        throw failure(path, line(node), "parameters 模块不能带属性");
                    }
                    parameters = HtmlParameterDeclarations.parse(path, rawText(path, element), line(node));
                }
                case "template" -> template = copyMarkup(registry, path, element, 0);
                default -> throw failure(path, line(node), "未知顶层模块: " + tag);
            }
        }
        if (template == null) throw failure(path, 0, "缺少 template 模块");
        if (!parser.getErrors().isEmpty()) {
            System.getLogger(SimpleHtmlParser.class.getName()).log(System.Logger.Level.WARNING,
                    "HTML 标记容错 | 文件=" + path + " | " + parser.getErrors());
        }
        List<HtmlImport> declarations = imports.declarations();
        var features = HtmlContentFeatures.of(declarations, style, lua, template, parameters);
        return new Parsed(path, features, declarations, parameters, style, lua, template, importRoot);
    }

    private static ElementData copyMarkup(HtmlRegister registry, String path, Element element, int depth) {
        if (depth > MAX_DEPTH) throw failure(path, line(element), "标记嵌套超过 " + MAX_DEPTH + " 层");
        String tag = element.normalName();
        if (tag.equals("parameters")) throw failure(path, line(element), "parameters 只能作为顶层模块声明");
        if (tag.equals("text") && (!element.sourceRange().isTracked()
                || !element.sourceRange().equals(element.endSourceRange()) || element.childNodeSize() != 0)) {
            throw failure(path, line(element), "text 必须自闭合，通过 text / value 属性提供内容");
        }
        Map<String, String> attrs = new LinkedHashMap<>();
        for (Attribute attribute : element.attributes()) {
            attrs.put(attribute.getKey().toLowerCase(Locale.ROOT), attribute.getValue());
        }
        List<ContentNode> children = new ArrayList<>();
        for (Node child : element.childNodes()) {
            if (child instanceof Element nested) {
                children.add(copyMarkup(registry, path, nested, depth + 1));
            } else if (child instanceof TextNode text) {
                String value = text.getWholeText();
                if (!value.isEmpty() && (!value.isBlank() || value.indexOf('\n') < 0 && value.indexOf('\r') < 0)) {
                    children.add(new ParsedText(value));
                }
            } else if (!(child instanceof Comment)) {
                throw failure(path, line(child), "不支持的模板内容: " + child.nodeName());
            }
        }
        String scope = "";
        var factories = new LinkedHashMap<String, NodeWatch.Factory>();
        var expressions = new LinkedHashMap<String, String>();
        if (registry != null) {
            if (attrs.containsKey("scope")) {
                scope = attrs.remove("scope").toLowerCase(Locale.ROOT);
                if (scope.isEmpty() || scope.matches(".*[:@\\s].*")) {
                    throw failure(path, line(element), "无效 scope 名 " + scope);
                }
            }
            for (String attr : List.copyOf(attrs.keySet())) {
                String key = attr.endsWith(":") ? attr.substring(0, attr.length() - 1) : attr;
                if (!registry.contains(HtmlRegister.Domain.SCOPE, key)) continue;
                String expression = attrs.remove(attr);
                if (expressions.put(key, expression) != null) throw failure(path, line(element), "分域声明重复 " + key);
                factories.put(key, (root, host) -> registry.scopeMethod(key).create(key, expression, root, host));
            }
        }
        boolean boundary = registry != null && (!scope.isEmpty() || !factories.isEmpty()
                || registry.isScope(tag) || tag.equals("slot") || tag.equals("import"));
        return new ParsedElement(tag, scope, boundary, Collections.unmodifiableMap(factories),
                Collections.unmodifiableMap(expressions), Collections.unmodifiableMap(attrs), List.copyOf(children));
    }

    private static String rawText(String path, Element element) {
        StringBuilder result = new StringBuilder();
        for (Node child : element.childNodes()) {
            if (!(child instanceof TextNode text)) throw failure(path, line(child), "原文模块不能包含子元素");
            result.append(text.getWholeText());
        }
        return result.toString();
    }

    /** 保护比较运算符、实体原文和 CSS 子代选择器。替换不改变行号。 */
    private static String protectRawModules(String path, String source) {
        StringBuilder result = new StringBuilder();
        Matcher matcher = RAW_MODULE.matcher(source);
        int cursor = 0;
        while (matcher.find(cursor)) {
            result.append(source, cursor, matcher.end());
            cursor = matcher.end();
            if (matcher.group(1) == null) continue;
            Matcher close = Pattern.compile("</" + matcher.group(1) + "\\s*>", Pattern.CASE_INSENSITIVE).matcher(source);
            if (!close.find(cursor)) {
                int line = 1 + (int) source.substring(0, matcher.start()).chars().filter(c -> c == '\n').count();
                throw failure(path, line, "原文模块未闭合: " + matcher.group(1));
            }
            result.append(source.substring(cursor, close.start()).replace("&", "&amp;")
                    .replace("<", "&lt;").replace(">", "&gt;"));
            result.append(source, close.start(), close.end());
            cursor = close.end();
        }
        return result.append(source, cursor, source.length()).toString();
    }

    static int line(Node node) {
        return node.sourceRange().isTracked() ? node.sourceRange().start().lineNumber() : 0;
    }

    static IllegalArgumentException failure(String path, int line, String message) {
        return new IllegalArgumentException("[HtmlParser] " + path + (line <= 0 ? "" : ":" + line) + ": " + message);
    }

    private record Parsed(String path, FileFeatures features, List<HtmlImport> importDeclarations,
                          Set<String> parameterKeys, String styleSource, String luaSource,
                          ElementData template, ElementData imports) implements ParsedFile {}
    private record ParsedElement(String tag, String scopeId, boolean scopeBoundary,
                                 Map<String, NodeWatch.Factory> watchFactories, Map<String, String> watchExpressions,
                                 Map<String, String> attrs, List<ContentNode> children) implements ElementData {}
    private record ParsedText(String text) implements TextData {}
}

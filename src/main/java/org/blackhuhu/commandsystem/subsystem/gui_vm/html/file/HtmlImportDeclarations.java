package org.blackhuhu.commandsystem.subsystem.gui_vm.html.file;

import org.blackhuhu.commandsystem.api.sub_system.html.file.HtmlImport;
import org.blackhuhu.commandsystem.api.sub_system.html.file.HtmlImport.Kind;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.blackhuhu.commandsystem.subsystem.gui_vm.html.file.SimpleHtmlParser.failure;
import static org.blackhuhu.commandsystem.subsystem.gui_vm.html.file.SimpleHtmlParser.line;

/** 一份文件的所有顶层 import 共用路径与别名检查。行号只用于诊断。 */
final class HtmlImportDeclarations {
    private static final Pattern AS = Pattern.compile("(?i)as\\s+(\\S+)");
    private static final Pattern HTML_ALIAS = Pattern.compile("[A-Za-z][A-Za-z0-9_-]*");
    private static final Set<String> RESERVED = Set.of("template", "style", "css", "lua", "import", "parameters");

    private final String file;
    private final List<HtmlImport> declarations = new ArrayList<>();
    private final Set<String> paths = new HashSet<>();
    private final Set<String> aliases = new HashSet<>();
    private final Set<String> htmlAliases = new HashSet<>();

    HtmlImportDeclarations(String file) {
        this.file = file;
    }

    List<HtmlImport> declarations() {
        return List.copyOf(declarations);
    }

    void collect(Element element, int depth) {
        int firstLine = line(element);
        if (depth > SimpleHtmlParser.MAX_DEPTH) throw failure(file, firstLine, "import 嵌套过深");
        boolean hasText = false;
        for (Node node : element.childNodes()) {
            if (node instanceof TextNode text && !text.getWholeText().isBlank()) hasText = true;
        }
        if (element.hasAttr("path")) {
            if (hasText || element.childrenSize() > 0) {
                throw failure(file, firstLine, "顶层 import 声明不能包含投影内容");
            }
            String alias = element.hasAttr("name") ? element.attr("name") : element.attr("as");
            add(element.attr("path"), alias, firstLine, true);
        } else if (element.childrenSize() > 0) {
            if (hasText) throw failure(file, firstLine, "import 不能混用文本声明和子标签");
            for (Element child : element.children()) collect(child, depth + 1);
        } else if (hasText) {
            String[] lines = element.wholeText().split("\\R", -1);
            for (int i = 0; i < lines.length; i++) {
                String declaration = lines[i].trim();
                if (!declaration.isEmpty()) parseLine(declaration, firstLine + i);
            }
        }
    }

    private void parseLine(String declaration, int number) {
        String path;
        String rest;
        char first = declaration.charAt(0);
        if (first == '\'' || first == '"') {
            int close = declaration.indexOf(first, 1);
            if (close < 0) throw failure(file, number, "import 路径引号未闭合: " + declaration);
            path = declaration.substring(1, close);
            rest = declaration.substring(close + 1).trim();
        } else {
            int end = 0;
            while (end < declaration.length() && !Character.isWhitespace(declaration.charAt(end))) end++;
            path = declaration.substring(0, end);
            rest = declaration.substring(end).trim();
        }
        String alias = "";
        if (!rest.isEmpty()) {
            Matcher matcher = AS.matcher(rest);
            if (!matcher.matches()) throw failure(file, number, "import 应为 路径 as 别名: " + declaration);
            alias = matcher.group(1);
        }
        add(path, alias, number, false);
    }

    private void add(String path, String alias, int number, boolean legacy) {
        String lower = path.toLowerCase(Locale.ROOT);
        Kind kind;
        if (lower.endsWith(".lua")) kind = Kind.LUA;
        else if (lower.endsWith(".html")) kind = Kind.HTML;
        else if (lower.endsWith(".css")) kind = Kind.CSS;
        else throw failure(file, number, "import 只接受 .lua / .css / .html 文件: " + path);
        if (!paths.add(path)) throw failure(file, number, "重复的 import 声明: " + path);
        if (kind == Kind.LUA) {
            if (!HtmlParameterDeclarations.validLuaName(alias)) {
                throw failure(file, number, "Lua import 需要合法且非保留的标识符作别名: " + path + " / " + alias);
            }
            if (path.indexOf('"') >= 0 || path.indexOf('\'') >= 0 || path.indexOf('\n') >= 0 || path.indexOf('\r') >= 0) {
                throw failure(file, number, "Lua import 路径不能包含引号或换行: " + path);
            }
        } else if (kind == Kind.HTML && !(legacy && alias.isBlank())) {
            String tag = alias.toLowerCase(Locale.ROOT);
            if (!HTML_ALIAS.matcher(alias).matches() || RESERVED.contains(tag)) {
                throw failure(file, number, "HTML import 需要合法且非保留的标签名作别名: " + path + " / " + alias);
            }
            if (!htmlAliases.add(tag)) throw failure(file, number, "HTML 别名重复: " + alias);
        } else if (kind == Kind.CSS && !legacy && !alias.isEmpty()) {
            throw failure(file, number, "CSS 声明只写路径: " + path);
        }
        if (!alias.isBlank() && !aliases.add(alias)) throw failure(file, number, "别名重复: " + alias);
        declarations.add(new HtmlImport(path, alias, kind));
    }
}

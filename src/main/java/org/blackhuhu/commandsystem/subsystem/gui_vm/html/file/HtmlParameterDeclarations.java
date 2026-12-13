package org.blackhuhu.commandsystem.subsystem.gui_vm.html.file;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** 只解析参数名单。是否在 Lua 顶层声明为业务字段，由装载该代码页的页面核实。 */
final class HtmlParameterDeclarations {
    private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Set<String> LUA_RESERVED = Set.of(
            "and", "break", "do", "else", "elseif", "end", "false", "for", "function", "goto", "if", "in",
            "local", "nil", "not", "or", "repeat", "return", "then", "true", "until", "while", "_ENV");
    private static final Set<String> HTML_RESERVED = Set.of(
            "id", "class", "text", "value", "placeholder", "maxlength", "style", "path", "name", "as",
            "src", "disabled", "track-by", "row-height", "popup", "if", "for", "scope",
            "onclick", "onmousedown", "onmouseup", "onmousemove", "onmouseenter", "onmouseleave", "ondrag",
            "onscroll", "onkeydown", "onkeyup", "onchar", "oninput", "onsubmit", "onfocus", "onblur");

    private HtmlParameterDeclarations() {}

    static boolean validLuaName(String name) {
        return NAME.matcher(name).matches() && !LUA_RESERVED.contains(name);
    }

    static Set<String> parse(String path, String text, int firstLine) {
        Map<String, String> folded = new LinkedHashMap<>();
        String[] lines = text.split("\\R", -1);
        for (int i = 0; i < lines.length; i++) {
            for (String token : lines[i].trim().split("\\s+")) {
                if (token.isEmpty()) continue;
                String key = token.toLowerCase(Locale.ROOT);
                if (!validLuaName(token) || HTML_RESERVED.contains(key)) {
                    throw SimpleHtmlParser.failure(path, firstLine + i, "参数必须是未保留的 Lua 字段名: " + token);
                }
                String previous = folded.putIfAbsent(key, token);
                if (previous != null) {
                    throw SimpleHtmlParser.failure(path, firstLine + i, "参数重复或仅大小写不同: " + previous + " / " + token);
                }
            }
        }
        return Collections.unmodifiableSet(new LinkedHashSet<>(folded.values()));
    }
}

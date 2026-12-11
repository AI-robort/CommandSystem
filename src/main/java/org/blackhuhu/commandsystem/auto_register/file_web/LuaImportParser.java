package org.blackhuhu.commandsystem.auto_register.file_web;

import org.blackhuhu.commandsystem.api.database.file_web.detail_file.LuaFileDetail;

import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 逐行识别 import 指令；Lua 注释、短字符串和长字符串内的文本不参与匹配。 */
final class LuaImportParser {
    private static final Pattern PREFIX = Pattern.compile("(?m)^[\\t ]*(import)[\\t ]+");
    private static final Pattern IMPORT = Pattern.compile(
            "import[\\t ]+(?:\"([^\"\\r\\n]+)\"|'([^'\\r\\n]+)'|([^\\s\"']+))"
                    + "[\\t ]+as[\\t ]+([A-Za-z_][A-Za-z0-9_]*)[\\t ]*;?[\\t ]*(?:--[^\\r\\n]*)?");
    private static final Pattern LONG_OPEN = Pattern.compile("\\[(=*)\\[");
    private static final Set<String> RESERVED = Set.of(
            "and", "break", "do", "else", "elseif", "end", "false", "for", "function",
            "goto", "if", "in", "local", "nil", "not", "or", "repeat", "return", "then",
            "true", "until", "while", "_ENV");

    private LuaImportParser() {
    }

    static LuaFileDetail parse(String source, String filePath) throws IOException {
        if (source.startsWith("\uFEFF")) {
            source = " " + source.substring(1);
        }
        Matcher prefix = PREFIX.matcher(source);
        if (!prefix.find()) return new Parsed(source, Map.of());

        char[] clean = source.toCharArray();
        char[] visible = visibleCode(source);
        Map<String, String> wiring = new LinkedHashMap<>();
        Map<String, String> aliases = new HashMap<>();
        do {
            int keyword = prefix.start(1);
            if (visible[keyword] != 'i') {
                continue;
            }
            int end = prefix.end();
            while (end < source.length() && source.charAt(end) != '\r' && source.charAt(end) != '\n') {
                end++;
            }
            Matcher directive = IMPORT.matcher(source).region(keyword, end);
            if (!directive.matches()) {
                throw invalid(filePath, source, keyword, "须使用 import 文件路径 as 别名");
            }
            String path = directive.group(1) != null ? directive.group(1)
                    : directive.group(2) != null ? directive.group(2) : directive.group(3);
            String alias = directive.group(4);
            if (RESERVED.contains(alias)) {
                throw invalid(filePath, source, keyword, "别名不能是 Lua 保留字: " + alias);
            }
            if (!path.toLowerCase(Locale.ROOT).endsWith(".lua")) {
                throw invalid(filePath, source, keyword, "Lua import 只能引用 .lua 文件: " + path);
            }
            String oldAlias = wiring.putIfAbsent(path, alias);
            if (oldAlias != null && !oldAlias.equals(alias)) {
                throw invalid(filePath, source, keyword, "同一文件不能使用多个别名: " + path);
            }
            String oldPath = aliases.putIfAbsent(alias, path);
            if (oldPath != null && !oldPath.equals(path)) {
                throw invalid(filePath, source, keyword, "别名重复: " + alias);
            }
            blank(clean, prefix.start(), end);
        } while (prefix.find());
        return new Parsed(new String(clean), Collections.unmodifiableMap(wiring));
    }

    private static char[] visibleCode(String source) {
        char[] visible = source.toCharArray();
        int i = 0;
        while (i < source.length()) {
            int start = i;
            boolean comment = source.startsWith("--", i);
            int opening = comment ? i + 2 : i;
            Matcher longOpen = opening < source.length() && source.charAt(opening) == '['
                    ? LONG_OPEN.matcher(source).region(opening, source.length()) : null;
            if (longOpen != null && longOpen.lookingAt()) {
                String close = "]" + longOpen.group(1) + "]";
                int end = source.indexOf(close, longOpen.end());
                i = end < 0 ? source.length() : end + close.length();
            } else if (comment) {
                i += 2;
                while (i < source.length() && source.charAt(i) != '\n' && source.charAt(i) != '\r') {
                    i++;
                }
            } else if (source.charAt(i) == '\'' || source.charAt(i) == '"') {
                char quote = source.charAt(i++);
                while (i < source.length()) {
                    char current = source.charAt(i++);
                    if (current == '\\' && i < source.length()) {
                        i++;
                    } else if (current == quote) {
                        break;
                    }
                }
            } else {
                i++;
                continue;
            }
            blank(visible, start, i);
        }
        return visible;
    }

    private static void blank(char[] chars, int start, int end) {
        for (int i = start; i < end; i++) {
            if (chars[i] != '\r' && chars[i] != '\n') {
                chars[i] = ' ';
            }
        }
    }

    private static IOException invalid(String file, String source, int offset, String reason) {
        int line = 1;
        for (int i = 0; i < offset; i++) {
            char c = source.charAt(i);
            if (c == '\r' || c == '\n' && (i == 0 || source.charAt(i - 1) != '\r')) line++;
        }
        return new IOException(file + ":" + line + ": " + reason);
    }

    private record Parsed(String source, Map<String, String> imports) implements LuaFileDetail {}
}

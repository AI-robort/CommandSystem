package org.blackhuhu.commandsystem.subsystem.file_web;

import org.blackhuhu.commandsystem.api.database.file.FileWebParser;
import org.blackhuhu.commandsystem.api.subsystem.file_web.RegisterFileWebParser;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.jetbrains.annotations.ApiStatus;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;

/** 保留样式原文，只将顶层的本地 @import 声明交给文件网。 */
@Version("1.0")
@RegisterFileWebParser("css")
public final class CssWebParser implements FileWebParser {
    private static final Pattern REFERENCE = Pattern.compile(
            "(?i)@import\\s*(?:\"([^\"]+)\"|'([^']+)'|url\\(\\s*(?:\"([^\"]+)\"|'([^']+)'|([^\\s()'\"]+))\\s*\\))");

    @Override public List<Import> parse(DataObject file) throws IOException {
        return imports(file.get("content").orElseThrow().toJava(String.class));
    }

    static List<Import> imports(String source) throws IOException {
        var result = new ArrayList<Import>();
        for (String part : statements(source, null)) {
            if (!part.regionMatches(true, 0, "@import", 0, 7)) continue;
            var matcher = REFERENCE.matcher(part);
            if (!matcher.matches()) throw new IOException("无效的 CSS @import " + part);
            int group = 1;
            while (matcher.group(group) == null) group++;
            String path = matcher.group(group);
            if (!path.toLowerCase(Locale.ROOT).endsWith(".css"))
                throw new IOException("CSS 只能导入样式表 " + path);
            result.add(new Import(path, ""));
        }
        return List.copyOf(result);
    }

    /** 标签的 style 属性。字符串和函数参数中的分号不结束属性。 */
    static Map<String, String> declarations(String source) throws IOException {
        var result = new LinkedHashMap<String, String>();
        for (String part : statements(source, null)) {
            int colon = part.indexOf(':');
            if (colon < 1 || part.substring(colon + 1).isBlank()) throw new IOException("无效的内联样式 " + part);
            result.putLast(part.substring(0, colon).strip().toLowerCase(Locale.ROOT), part.substring(colon + 1).strip());
        }
        return result;
    }

    /** 更新帧按文件声明顺序取样式规则，沿用文件网处理注释、引号和函数参数的规则。 */
    @ApiStatus.Internal
    public static void rules(String source, BiConsumer<String, Map<String, String>> visitor) throws IOException {
        for (String statement : statements(source, visitor)) {
            if (!statement.regionMatches(true, 0, "@import", 0, 7))
                throw new IOException("CSS 规则缺少声明块 " + statement);
        }
    }

    private static List<String> statements(String source, BiConsumer<String, Map<String, String>> visitor) throws IOException {
        var parts = new ArrayList<String>();
        var part = new StringBuilder();
        int braces = 0, parentheses = 0;
        int body = 0;
        String selector = "";
        char quote = 0;
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '\\' && i + 1 < source.length()) {
                if (braces == 0) part.append(c).append(source.charAt(i + 1));
                i++;
                continue;
            }
            if (quote != 0) {
                if (c == quote) quote = 0;
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (source.startsWith("/*", i)) {
                int end = source.indexOf("*/", i + 2);
                if (end < 0) throw new IOException("CSS 注释未闭合");
                i = end + 1;
                if (braces == 0) part.append(' ');
                continue;
            } else if (c == '(') {
                parentheses++;
            } else if (c == ')') {
                if (--parentheses < 0) throw new IOException("CSS 括号不匹配");
            } else if (parentheses == 0 && (c == '{' || c == '}')) {
                braces += c == '{' ? 1 : -1;
                if (braces < 0) throw new IOException("CSS 规则括号不匹配");
                if (visitor != null) {
                    if (braces > 1) throw new IOException("不支持嵌套的 CSS 规则");
                    if (c == '{') {
                        selector = part.toString().strip();
                        body = i + 1;
                    } else visitor.accept(selector, declarations(source.substring(body, i)));
                }
                part.setLength(0);
                continue;
            } else if (braces == 0 && parentheses == 0 && c == ';') {
                if (!part.toString().isBlank()) parts.add(part.toString().strip());
                part.setLength(0);
                continue;
            }
            if (braces == 0 && !(i == 0 && c == '\uFEFF')) part.append(c);
        }
        if (braces != 0 || parentheses != 0 || quote != 0) throw new IOException("CSS 声明未闭合");
        if (!part.toString().isBlank()) parts.add(part.toString().strip());
        return parts;
    }
}

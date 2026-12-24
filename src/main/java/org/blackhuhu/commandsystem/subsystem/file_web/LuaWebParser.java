package org.blackhuhu.commandsystem.subsystem.file_web;

import org.blackhuhu.commandsystem.api.database.file.FileWebParser;
import org.blackhuhu.commandsystem.api.subsystem.file_web.RegisterFileWebParser;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs;
import org.blackhuhu.commandsystem.util.LuaIdentifier;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** 保留 content 原文，source 去掉导入声明并保留行号，import 记录别名到相对路径的映射。 */
@Version("1.0")
@RegisterFileWebParser("lua")
public final class LuaWebParser implements FileWebParser {
    private static final Pattern IMPORT = Pattern.compile(
            "import[\\t ]+(?:\"([^\"\\r\\n]+)\"|'([^'\\r\\n]+)'|([^\\s\"']+))"
                    + "[\\t ]+as[\\t ]+([A-Za-z_][A-Za-z0-9_]*)[\\t ]*;?[\\t ]*(?:--[^\\r\\n]*)?");
    private static final Pattern LONG_STRING = Pattern.compile("\\[(=*)\\[");

    @Override public List<Import> parse(DataObject file) throws IOException {
        var script = script(file.get("content").orElseThrow().toJava(String.class));
        file.put("source", script.source());
        file.put("import", BuiltinCodecs.fromJava(DataObjectTypeRegister.shared(), DataTypes.OBJECT, script.aliases()));
        return script.imports();
    }

    record Script(String source, List<Import> imports, Map<String, String> aliases) {}

    /** 独立文件与 HTML 内联脚本使用相同的词法规则，扫描只产生静态声明。 */
    static Script script(String text) throws IOException {
        if (text.startsWith("\uFEFF")) text = " " + text.substring(1);
        var aliases = new LinkedHashMap<String, String>();
        var paths = new ArrayList<Import>();
        var source = text.toCharArray();
        boolean start = true;
        for (int i = 0; i < text.length();) {
            char c = text.charAt(i);
            if (c == '\r' || c == '\n') { start = true; i++; continue; }
            if (c == ' ' || c == '\t') { i++; continue; }
            if (start && text.startsWith("import", i) && i + 6 < text.length()
                    && (text.charAt(i + 6) == ' ' || text.charAt(i + 6) == '\t')) {
                int end = lineEnd(text, i);
                var directive = IMPORT.matcher(text).region(i, end);
                if (!directive.matches()) throw new IOException("Lua 导入应写为 import 路径 as 别名");
                String path = directive.group(1) != null ? directive.group(1)
                        : directive.group(2) != null ? directive.group(2) : directive.group(3);
                String alias = directive.group(4);
                if (!LuaIdentifier.isBindable(alias) || !path.toLowerCase(Locale.ROOT).endsWith(".lua"))
                    throw new IOException("无效的 Lua 导入 " + path + " as " + alias);
                var previous = aliases.putIfAbsent(alias, path);
                if (previous != null && !previous.equals(path)) throw new IOException("Lua 导入别名冲突 " + alias);
                paths.add(new Import(path, alias));
                Arrays.fill(source, i, end, ' ');
                i = end;
                continue;
            }
            start = false;
            // 跳过引号、单行注释、长字符串及 --[=[ ... ]=] 等长注释。
            boolean comment = text.startsWith("--", i);
            int open = comment ? i + 2 : i;
            if (open < text.length() && text.charAt(open) == '[') {
                var bracket = LONG_STRING.matcher(text).region(open, text.length());
                if (bracket.lookingAt()) {
                    String close = "]" + bracket.group(1) + "]";
                    int end = text.indexOf(close, bracket.end());
                    if (end == -1) throw new IOException("Lua 长字符串或注释未结束");
                    i = end + close.length();
                    continue;
                }
            }
            if (comment) i = lineEnd(text, open);
            else if (c == '\'' || c == '"') {
                i++;
                while (i < text.length()) {
                    char next = text.charAt(i++);
                    if (next == c) break;
                    if (next == '\\' && i < text.length()) i++;
                }
            } else i++;
        }
        return new Script(new String(source), List.copyOf(paths), Collections.unmodifiableMap(aliases));
    }

    private static int lineEnd(String text, int offset) {
        while (offset < text.length() && text.charAt(offset) != '\r' && text.charAt(offset) != '\n') offset++;
        return offset;
    }
}

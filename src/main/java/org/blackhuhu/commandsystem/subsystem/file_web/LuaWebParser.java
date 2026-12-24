package org.blackhuhu.commandsystem.subsystem.file_web;

import net.neoforged.neoforge.common.util.Lazy;
import org.blackhuhu.commandsystem.api.database.file.FileWebDocumentParser;
import org.blackhuhu.commandsystem.api.subsystem.file_web.RegisterFileWebParser;
import org.blackhuhu.commandsystem.api.subsystem.lua.LuaFile;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebImport;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs;
import org.blackhuhu.commandsystem.util.LuaIdentifier;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;
import org.jetbrains.annotations.ApiStatus;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;

/** 保留 content 原文，source 去掉导入声明并保留行号，import 记录别名到相对路径的映射。 */
@Version("1.0")
@RegisterFileWebParser("lua")
public final class LuaWebParser implements FileWebDocumentParser.ScriptProvider {
    private static final Pattern IMPORT = Pattern.compile(
            "import[\\t ]+(?:\"([^\"\\r\\n]+)\"|'([^'\\r\\n]+)'|([^\\s\"']+))"
                    + "[\\t ]+as[\\t ]+([A-Za-z_][A-Za-z0-9_]*)[\\t ]*;?[\\t ]*(?:--[^\\r\\n]*)?");
    private static final Pattern LONG_STRING = Pattern.compile("\\[(=*)\\[");

    @Override public Document parseDocument(DataObject file) throws IOException {
        var script = script(file.get("content").orElseThrow().toJava(String.class));
        file.put("source", script.source());
        file.put("import", BuiltinCodecs.fromJava(DataObjectTypeRegister.shared(), DataTypes.OBJECT, script.aliases()));
        return script;
    }

    record Script(String source, List<Import> imports, Map<String, String> aliases, int topReturn) implements Document {
        @Override public LuaFile view(FileWebImport node, Function<String, FileWebImport> resolve) {
            return new LuaFileView(node) {
                private final Lazy<Map<String, LuaFile>> links = Lazy.of(() -> {
                    var result = new LinkedHashMap<String, LuaFile>();
                    aliases.forEach((key, path) -> result.put(key, (LuaFile) resolve.apply(path)));
                    return Collections.unmodifiableMap(result);
                });

                @Override protected String source() { return Script.this.source; }
                @Override protected Map<String, LuaFile> dependencies() { return links.get(); }
            };
        }
    }

    /** 将嵌入声明放在文件级 return 前，既能捕获本页 local，也允许页面返回导出表。 */
    @ApiStatus.Internal
    public static String withFunctions(String source, String functions) {
        if (functions.isEmpty()) return source;
        try {
            int at = script(source).topReturn();
            return source.substring(0, at) + functions + source.substring(at);
        } catch (IOException invalid) {
            throw new IllegalArgumentException("页面 Lua 源码无效", invalid);
        }
    }

    /** 独立文件与 HTML 内联脚本使用相同的词法规则，扫描只产生静态声明。 */
    static Script script(String text) throws IOException {
        if (text.startsWith("\uFEFF")) text = " " + text.substring(1);
        var aliases = new LinkedHashMap<String, String>();
        var paths = new ArrayList<Import>();
        var source = text.toCharArray();
        boolean start = true;
        int depth = 0, topReturn = text.length();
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
            if (c == '_' || Character.isLetter(c)) {
                int begin = i++;
                while (i < text.length() && (text.charAt(i) == '_' || Character.isLetterOrDigit(text.charAt(i)))) i++;
                switch (text.substring(begin, i)) {
                    case "function", "do", "if", "repeat" -> depth++;
                    case "end", "until" -> depth--;
                    case "return" -> { if (depth == 0) topReturn = Math.min(topReturn, begin); }
                }
                continue;
            }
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
        return new Script(new String(source), List.copyOf(paths), Collections.unmodifiableMap(aliases), topReturn);
    }

    private static int lineEnd(String text, int offset) {
        while (offset < text.length() && text.charAt(offset) != '\r' && text.charAt(offset) != '\n') offset++;
        return offset;
    }
}

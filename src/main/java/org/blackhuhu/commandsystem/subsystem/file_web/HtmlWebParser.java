package org.blackhuhu.commandsystem.subsystem.file_web;

import org.blackhuhu.commandsystem.api.database.file.FileWebParser;
import org.blackhuhu.commandsystem.api.subsystem.file_web.RegisterFileWebParser;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.jsoup.Jsoup;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** 只认实际的 import 标签，忽略注释、脚本字符串和普通属性中的相似文本。 */
@Version("1.0")
@RegisterFileWebParser("html")
public final class HtmlWebParser implements FileWebParser {
    private static final Pattern LINE = Pattern.compile(
            "(?:\"([^\"]+)\"|'([^']+)'|([^\\s\"']+))(?:\\s+(?i:as)\\s+(\\S+))?");

    @Override public List<Import> parse(DataObject file) throws IOException {
        var page = Jsoup.parse(file.get("content").orElseThrow().toJava(String.class));
        var paths = new ArrayList<Import>();
        for (var entry : page.getElementsByTag("import")) {
            if (entry.hasAttr("path")) {
                var path = entry.attr("path");
                if (path.isBlank()) throw new IOException("HTML import 缺少 path");
                String nickname = entry.hasAttr("name") ? entry.attr("name")
                        : entry.hasAttr("as") ? entry.attr("as") : entry.attr("alias");
                paths.add(new Import(path, nickname));
                continue;
            }
            if (!entry.children().isEmpty()) {
                if (entry.hasText() && !entry.ownText().isBlank()) throw new IOException("不能混用文本导入和子标签");
                continue;
            }
            if (entry.wholeText().isBlank()) throw new IOException("HTML import 缺少路径");
            for (String line : entry.wholeText().lines().toList()) {
                if (line.isBlank()) continue;
                var declaration = LINE.matcher(line.strip());
                if (!declaration.matches()) throw new IOException("无效的 HTML 导入 " + line);
                var path = declaration.group(1) != null ? declaration.group(1)
                        : declaration.group(2) != null ? declaration.group(2) : declaration.group(3);
                paths.add(new Import(path, declaration.group(4) == null ? "" : declaration.group(4)));
            }
        }
        return paths;
    }
}

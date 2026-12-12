package org.blackhuhu.commandsystem.subsystem.html.tree;

import org.blackhuhu.commandsystem.api.html.file.ElementData;
import org.blackhuhu.commandsystem.api.html.file.ParsedFile;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** 同一事件声明共享编译好的函数。仅调整样式或移动节点不会改变事件函数名。 */
public final class HtmlEvents {
    private HtmlEvents() {}

    private static final Map<String, String> PARAMETERS = Map.ofEntries(
            Map.entry("onclick", "x,y,button"), Map.entry("onmousedown", "x,y,button"),
            Map.entry("onmouseup", "x,y,button"), Map.entry("onmousemove", "x,y"),
            Map.entry("onmouseenter", "x,y"), Map.entry("onmouseleave", "x,y"),
            Map.entry("ondrag", "x,y,button,dragX,dragY"), Map.entry("onscroll", "x,y,scrollX,scrollY"),
            Map.entry("onkeydown", "key,scanCode,modifiers"), Map.entry("onkeyup", "key,scanCode,modifiers"),
            Map.entry("onchar", "character,modifiers"));

    static String event(String attribute) {
        String name = attribute.endsWith(":") ? attribute.substring(0, attribute.length() - 1) : attribute;
        return PARAMETERS.containsKey(name) ? name : null;
    }

    static String function(String attribute, String body) {
        var bytes = (attribute + "\n" + body).getBytes(StandardCharsets.UTF_8);
        return "__html_" + UUID.nameUUIDFromBytes(bytes).toString().replace("-", "");
    }

    public static String append(ParsedFile file, String lua) {
        var functions = new LinkedHashMap<String, String>();
        collect(file.template(), functions);
        return functions.isEmpty() ? lua : lua + "\n" + String.join("\n", functions.values());
    }

    private static void collect(ElementData element, Map<String, String> functions) {
        element.attrs().forEach((key, code) -> {
            String event = event(key);
            if (event == null || code.isBlank()) return;
            String name = function(key, code);
            String body = key.endsWith(":") ? "return " + code : code;
            functions.putIfAbsent(name, "function " + name + "(" + PARAMETERS.get(event) + ",...)\n" + body + "\nend");
        });
        for (var child : element.children()) {
            if (child instanceof ElementData nested) collect(nested, functions);
        }
    }
}
